use rmcp::handler::server::wrapper::Parameters;
use rmcp::{schemars, tool, tool_router};
use serde::Deserialize;

use super::lists::{did_you_mean, internal};
use super::{Alfred, Reply};
use crate::matching::{Match, find_in, key as name_key};
use crate::people::{
    self, AddOutcome, GiftIdea, NewPerson, Person, PersonPatch, parse_birthday, person_birthday,
    resolve_person,
};

#[derive(Debug, Deserialize, schemars::JsonSchema)]
pub struct AddPersonArgs {
    /// The person's name, e.g. "Kate".
    pub name: String,
    /// How they relate to Dan, e.g. "sister" or "mum".
    #[serde(default)]
    pub relationship: Option<String>,
    /// Other names they go by.
    #[serde(default)]
    pub nicknames: Option<Vec<String>>,
    /// Birthday as MM-DD, or YYYY-MM-DD when the year is known.
    #[serde(default)]
    pub birthday: Option<String>,
    /// Anything else worth knowing.
    #[serde(default)]
    pub notes: Option<String>,
}

#[derive(Debug, Deserialize, schemars::JsonSchema)]
pub struct UpdatePersonArgs {
    /// Who to update: a name, nickname, or "my sister".
    pub person: String,
    /// New name.
    #[serde(default)]
    pub name: Option<String>,
    /// New relationship, e.g. "sister". An empty string clears it.
    #[serde(default)]
    pub relationship: Option<String>,
    /// Replaces all their nicknames. An empty list clears them.
    #[serde(default)]
    pub nicknames: Option<Vec<String>>,
    /// Birthday as MM-DD, or YYYY-MM-DD. An empty string clears it.
    #[serde(default)]
    pub birthday: Option<String>,
    /// New notes. An empty string clears them.
    #[serde(default)]
    pub notes: Option<String>,
}

#[derive(Debug, Deserialize, schemars::JsonSchema)]
pub struct PersonArgs {
    /// Who: a name, nickname, or a relationship like "my mum".
    pub person: String,
}

#[derive(Debug, Deserialize, schemars::JsonSchema)]
pub struct AddGiftArgs {
    /// Who the gift is for: a name, nickname, or "my sister".
    pub person: String,
    /// The gift idea, e.g. "a pottery class".
    pub idea: String,
    /// Optional extra notes, e.g. a size or a link.
    #[serde(default)]
    pub notes: Option<String>,
}

#[derive(Debug, Deserialize, schemars::JsonSchema)]
pub struct ListGiftsArgs {
    /// Who the gifts are for: a name, nickname, or "my sister".
    pub person: String,
    /// Also show ideas already bought. Defaults to false.
    #[serde(default)]
    pub include_bought: Option<bool>,
}

#[derive(Debug, Deserialize, schemars::JsonSchema)]
pub struct GiftArgs {
    /// Who the gift is for: a name, nickname, or "my sister".
    pub person: String,
    /// The idea: its number from list_gift_ideas (e.g. "2"), or its text.
    pub idea: String,
}

fn non_empty(s: &str) -> Option<&str> {
    Some(s.trim()).filter(|s| !s.is_empty())
}

/// "the pottery class" from "a pottery class".
fn the_idea(idea: &str) -> String {
    let lower = idea.to_lowercase();
    let rest = ["a ", "an ", "the "]
        .iter()
        .find(|a| lower.starts_with(*a))
        .map_or(idea, |a| &idea[a.len()..]);
    format!("the {rest}")
}

impl Alfred {
    async fn all_people(&self) -> Result<Vec<Person>, String> {
        people::live_people(&self.pool).await.map_err(internal)
    }

    async fn resolve_person(&self, query: &str) -> Result<Person, String> {
        let all = self.all_people().await?;
        if all.is_empty() {
            return Err("You haven't told me about anyone yet.".to_string());
        }
        match resolve_person(query, &all) {
            Match::One(p) => Ok(p.clone()),
            Match::Ambiguous(hits) => Err(did_you_mean(&hits, |p: &Person| &p.name)),
            Match::None => Err(format!("I don't know anyone called {}.", query.trim())),
        }
    }

    /// Resolves a gift idea: a number indexes the unbought ideas in creation order;
    /// text matches unbought ideas, then bought ones.
    async fn resolve_gift(&self, person: &Person, query: &str) -> Result<GiftIdea, String> {
        let all = people::gift_ideas(&self.pool, &person.id, true)
            .await
            .map_err(internal)?;
        let (open, bought): (Vec<GiftIdea>, Vec<GiftIdea>) =
            all.into_iter().partition(|g| !g.bought);
        let query = query.trim();
        if let Ok(n) = query.trim_end_matches('.').parse::<usize>() {
            return n
                .checked_sub(1)
                .and_then(|i| open.get(i))
                .cloned()
                .ok_or_else(|| format!("{} has no gift idea {n}.", person.name));
        }
        match find_in(query, &[&open, &bought], |g| &g.idea) {
            Match::One(g) => Ok(g.clone()),
            Match::Ambiguous(hits) => Err(did_you_mean(&hits, |g: &GiftIdea| &g.idea)),
            Match::None => Err(format!(
                "There's no {query} on {}'s gift ideas.",
                person.name
            )),
        }
    }
}

fn validate_birthday(b: Option<&str>) -> Result<(), String> {
    match b.and_then(non_empty) {
        Some(b) => parse_birthday(b).map(|_| ()).map_err(|_| {
            "The birthday must be a real date like 03-14, or 1990-03-14 with the year.".to_string()
        }),
        None => Ok(()),
    }
}

#[tool_router(router = people_router, vis = "pub(super)")]
impl Alfred {
    #[tool(
        description = "Remember a person in Dan's life, with optional relationship (e.g. sister), nicknames, birthday (MM-DD, or YYYY-MM-DD when the year is known) and notes."
    )]
    async fn add_person(&self, Parameters(args): Parameters<AddPersonArgs>) -> Reply {
        let name = args.name.trim();
        if name.is_empty() {
            return Err("A person needs a name.".to_string());
        }
        validate_birthday(args.birthday.as_deref())?;
        let new = NewPerson {
            name: name.to_string(),
            relationship: args.relationship,
            nicknames: args.nicknames.unwrap_or_default(),
            birthday: args.birthday,
            notes: args.notes,
        };
        match people::add_person(&self.pool, new)
            .await
            .map_err(internal)?
        {
            AddOutcome::Exists(p) => Ok(format!("You already have {}.", p.name)),
            AddOutcome::Added(p) => {
                let mut s = format!("Added {}", p.name);
                if let Some(r) = &p.relationship {
                    s.push_str(&format!(", your {r}"));
                }
                if let Some(b) = person_birthday(&p) {
                    s.push_str(&format!(", birthday {b}"));
                }
                s.push('.');
                Ok(s)
            }
        }
    }

    #[tool(
        description = "Change what Alfred knows about a person. Only the fields you pass change; nicknames are replaced as a whole. An empty string clears relationship, birthday or notes (e.g. birthday \"\" removes a wrong birthday)."
    )]
    async fn update_person(&self, Parameters(args): Parameters<UpdatePersonArgs>) -> Reply {
        if args.name.as_deref().is_some_and(|n| n.trim().is_empty()) {
            return Err("A person needs a name.".to_string());
        }
        validate_birthday(args.birthday.as_deref())?;
        let person = self.resolve_person(&args.person).await?;
        if let Some(name) = args.name.as_deref() {
            let k = name_key(name);
            let clash = self
                .all_people()
                .await?
                .into_iter()
                .find(|p| p.id != person.id && name_key(&p.name) == k);
            if let Some(other) = clash {
                return Err(format!("You already have {}.", other.name));
            }
        }
        let patch = PersonPatch {
            name: args.name,
            relationship: args.relationship,
            nicknames: args.nicknames,
            birthday: args.birthday,
            notes: args.notes,
        };
        let updated = people::update_person(&self.pool, &person.id, patch)
            .await
            .map_err(internal)?;
        Ok(format!("Updated {}.", updated.name))
    }

    #[tool(
        description = "Look up a person: name, relationship, birthday, nicknames, notes and how many gift ideas are unbought. person can be a name, a nickname, or a relationship like \"my mum\"."
    )]
    async fn find_person(&self, Parameters(args): Parameters<PersonArgs>) -> Reply {
        let p = self.resolve_person(&args.person).await?;
        let unbought = people::gift_ideas(&self.pool, &p.id, false)
            .await
            .map_err(internal)?
            .len();
        let mut s = p.name.clone();
        if let Some(r) = &p.relationship {
            s.push_str(&format!(", your {r}"));
        }
        s.push('.');
        if let Some(b) = person_birthday(&p) {
            s.push_str(&format!(" Birthday {b}."));
        }
        if !p.nicknames.is_empty() {
            s.push_str(&format!(" Also called {}.", p.nicknames.join(", ")));
        }
        if let Some(n) = &p.notes {
            s.push_str(&format!(" Notes: {n}."));
        }
        s.push_str(&match unbought {
            0 => " No gift ideas yet.".to_string(),
            1 => " 1 gift idea not bought yet.".to_string(),
            n => format!(" {n} gift ideas not bought yet."),
        });
        Ok(s)
    }

    #[tool(description = "List everyone Alfred knows about, with their relationship.")]
    async fn list_people(&self) -> Reply {
        let all = self.all_people().await?;
        if all.is_empty() {
            return Ok("You haven't told me about anyone yet.".to_string());
        }
        let parts: Vec<String> = all
            .iter()
            .map(|p| match &p.relationship {
                Some(r) => format!("{} ({r})", p.name),
                None => p.name.clone(),
            })
            .collect();
        Ok(parts.join(", "))
    }

    #[tool(description = "Save a gift idea for a person.")]
    async fn add_gift_idea(&self, Parameters(args): Parameters<AddGiftArgs>) -> Reply {
        let idea = args.idea.trim();
        if idea.is_empty() {
            return Err("What's the gift idea?".to_string());
        }
        let person = self.resolve_person(&args.person).await?;
        people::add_gift_idea(
            &self.pool,
            &person.id,
            idea,
            args.notes.as_deref().and_then(non_empty),
        )
        .await
        .map_err(internal)?;
        Ok(format!("Saved a gift idea for {}: {idea}.", person.name))
    }

    #[tool(
        description = "Read a person's gift ideas. Unbought ideas are numbered; with include_bought true, bought ones follow unnumbered."
    )]
    async fn list_gift_ideas(&self, Parameters(args): Parameters<ListGiftsArgs>) -> Reply {
        let person = self.resolve_person(&args.person).await?;
        let all = people::gift_ideas(&self.pool, &person.id, args.include_bought.unwrap_or(false))
            .await
            .map_err(internal)?;
        let open: Vec<String> = all
            .iter()
            .filter(|g| !g.bought)
            .enumerate()
            .map(|(n, g)| format!("{}. {}", n + 1, g.idea))
            .collect();
        let bought: Vec<&str> = all
            .iter()
            .filter(|g| g.bought)
            .map(|g| g.idea.as_str())
            .collect();
        if open.is_empty() && bought.is_empty() {
            return Ok(format!("No gift ideas for {} yet.", person.name));
        }
        let mut s = if open.is_empty() {
            format!("No unbought gift ideas for {}", person.name)
        } else {
            format!("Gift ideas for {}: {}", person.name, open.join(", "))
        };
        if bought.is_empty() {
            if open.is_empty() {
                s.push('.');
            }
        } else {
            s.push_str(&format!(". Bought: {}.", bought.join(", ")));
        }
        Ok(s)
    }

    #[tool(
        description = "Mark a gift idea as bought. idea is its number from list_gift_ideas (e.g. \"2\") or its text."
    )]
    async fn mark_gift_bought(&self, Parameters(args): Parameters<GiftArgs>) -> Reply {
        let person = self.resolve_person(&args.person).await?;
        let gift = self.resolve_gift(&person, &args.idea).await?;
        if gift.bought {
            return Ok(format!(
                "{} is already marked as bought.",
                the_idea(&gift.idea)
            ));
        }
        people::set_bought(&self.pool, &gift.id, true)
            .await
            .map_err(internal)?;
        Ok(format!("Marked {} as bought.", the_idea(&gift.idea)))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_idea_swaps_article() {
        assert_eq!(the_idea("a pottery class"), "the pottery class");
        assert_eq!(the_idea("An apron"), "the apron");
        assert_eq!(the_idea("scarf"), "the scarf");
        assert_eq!(the_idea("the book"), "the book");
    }
}
