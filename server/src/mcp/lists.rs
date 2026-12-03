use chrono::NaiveDate;
use rmcp::handler::server::wrapper::Parameters;
use rmcp::{schemars, tool, tool_router};
use serde::Deserialize;

use super::{Alfred, Reply};
use crate::matching::{Match, find, find_in};
use crate::store::{self, CreateOutcome, Item, List};

#[derive(Debug, Deserialize, schemars::JsonSchema)]
pub struct CreateListArgs {
    /// Name of the new list, e.g. "Shopping".
    pub name: String,
}

#[derive(Debug, Deserialize, schemars::JsonSchema)]
pub struct AddItemArgs {
    /// Which list, by name. Near matches are fine.
    pub list: String,
    /// The item to add, e.g. "milk".
    pub text: String,
    /// Optional due date as an ISO date, YYYY-MM-DD.
    #[serde(default)]
    pub due_date: Option<String>,
    /// Optional extra notes.
    #[serde(default)]
    pub notes: Option<String>,
}

#[derive(Debug, Deserialize, schemars::JsonSchema)]
pub struct ListItemsArgs {
    /// Which list, by name. Near matches are fine.
    pub list: String,
    /// Also show ticked-off items. Defaults to false.
    #[serde(default)]
    pub include_done: Option<bool>,
}

#[derive(Debug, Deserialize, schemars::JsonSchema)]
pub struct ItemArgs {
    /// Which list, by name. Near matches are fine.
    pub list: String,
    /// The item: its number from list_items (e.g. "2"), or its text.
    pub item: String,
}

pub(super) fn internal(e: anyhow::Error) -> String {
    tracing::error!("tool failed: {e:#}");
    "Sorry, something went wrong on the server.".to_string()
}

pub(super) fn did_you_mean<T>(hits: &[&T], name: impl Fn(&T) -> &str) -> String {
    let names: Vec<&str> = hits.iter().map(|h| name(h)).collect();
    format!("Did you mean: {}?", names.join(", "))
}

/// "(due Fri 5 Dec)" from an ISO date; unparseable stored dates are shown raw.
fn due_suffix(due: &str) -> String {
    match NaiveDate::parse_from_str(due, "%Y-%m-%d") {
        Ok(d) => format!(" (due {})", d.format("%a %-d %b")),
        Err(_) => format!(" (due {due})"),
    }
}

fn parse_due(due: Option<&str>) -> Result<Option<String>, String> {
    match due.map(str::trim).filter(|d| !d.is_empty()) {
        None => Ok(None),
        Some(d) => NaiveDate::parse_from_str(d, "%Y-%m-%d")
            .map(|date| Some(date.format("%Y-%m-%d").to_string()))
            .map_err(|_| "due_date must be a date like 2026-12-05.".to_string()),
    }
}

fn blank_to_none(s: Option<&str>) -> Option<&str> {
    s.map(str::trim).filter(|s| !s.is_empty())
}

impl Alfred {
    /// Resolves a spoken list name to one live list, or a spoken error.
    async fn resolve_list(&self, query: &str) -> Result<List, String> {
        let lists: Vec<List> = store::live_lists(&self.pool)
            .await
            .map_err(internal)?
            .into_iter()
            .map(|(l, _)| l)
            .collect();
        match find(query, &lists, |l| &l.name) {
            Match::One(l) => Ok(l.clone()),
            Match::Ambiguous(hits) => Err(did_you_mean(&hits, |l: &List| &l.name)),
            Match::None if lists.is_empty() => Err(format!(
                "There's no list called {}, and you have no lists yet.",
                query.trim()
            )),
            Match::None => {
                let names: Vec<&str> = lists.iter().map(|l| l.name.as_str()).collect();
                Err(format!(
                    "There's no list called {}. Your lists are: {}. Create one first?",
                    query.trim(),
                    names.join(", ")
                ))
            }
        }
    }

    /// Resolves an item. A number indexes the open items in position order (the
    /// numbering `list_items` shows). Text runs each matching step (exact, whole-word
    /// containment, typo) over open items then ticked-off items before trying the
    /// next, looser step, so an exact ticked-off "milk" beats open "milk chocolate".
    async fn resolve_item(&self, list: &List, query: &str) -> Result<Item, String> {
        let all = store::open_items(&self.pool, &list.id, true)
            .await
            .map_err(internal)?;
        let (open, done): (Vec<Item>, Vec<Item>) = all.into_iter().partition(|i| !i.done);
        let query = query.trim();
        if let Ok(n) = query.trim_end_matches('.').parse::<usize>() {
            return n
                .checked_sub(1)
                .and_then(|i| open.get(i))
                .cloned()
                .ok_or_else(|| format!("{} has no item {n}.", list.name));
        }
        match find_in(query, &[&open, &done], |i| &i.text) {
            Match::One(i) => Ok(i.clone()),
            Match::Ambiguous(hits) => Err(did_you_mean(&hits, |i: &Item| &i.text)),
            Match::None => Err(format!("There's no {query} on {}.", list.name)),
        }
    }
}

#[tool_router(router = lists_router, vis = "pub(super)")]
impl Alfred {
    #[tool(description = "List all lists with their number of open items.")]
    async fn list_lists(&self) -> Reply {
        let lists = store::live_lists(&self.pool).await.map_err(internal)?;
        if lists.is_empty() {
            return Ok("You have no lists yet.".to_string());
        }
        let parts: Vec<String> = lists
            .iter()
            .map(|(l, open)| format!("{} ({open})", l.name))
            .collect();
        Ok(parts.join(", "))
    }

    #[tool(description = "Create a new list.")]
    async fn create_list(&self, Parameters(args): Parameters<CreateListArgs>) -> Reply {
        let name = args.name.trim();
        if name.is_empty() {
            return Err("The list needs a name.".to_string());
        }
        match store::create_list(&self.pool, name)
            .await
            .map_err(internal)?
        {
            CreateOutcome::Created(l) => Ok(created_sentence(&l.name)),
            CreateOutcome::Exists(l) => Ok(format!("You already have a list called {}.", l.name)),
        }
    }

    #[tool(description = "Add an item to a list, with an optional due date and notes.")]
    async fn add_item(&self, Parameters(args): Parameters<AddItemArgs>) -> Reply {
        let text = args.text.trim();
        if text.is_empty() {
            return Err("What should I add?".to_string());
        }
        let due = parse_due(args.due_date.as_deref())?;
        let list = self.resolve_list(&args.list).await?;
        store::add_item(
            &self.pool,
            &list.id,
            text,
            due.as_deref(),
            blank_to_none(args.notes.as_deref()),
        )
        .await
        .map_err(internal)?;
        Ok(format!("Added {text} to {}.", list.name))
    }

    #[tool(
        description = "Read the items on a list. Open items are numbered; with include_done true, ticked-off items follow unnumbered."
    )]
    async fn list_items(&self, Parameters(args): Parameters<ListItemsArgs>) -> Reply {
        let list = self.resolve_list(&args.list).await?;
        let items = store::open_items(&self.pool, &list.id, args.include_done.unwrap_or(false))
            .await
            .map_err(internal)?;
        Ok(items_sentence(&list.name, &items))
    }

    #[tool(
        description = "Tick off an item. item is its number from list_items (e.g. \"2\") or its text."
    )]
    async fn complete_item(&self, Parameters(args): Parameters<ItemArgs>) -> Reply {
        let list = self.resolve_list(&args.list).await?;
        let item = self.resolve_item(&list, &args.item).await?;
        if item.done {
            return Ok(format!("{} is already ticked off.", item.text));
        }
        store::set_done(&self.pool, &item.id, true)
            .await
            .map_err(internal)?;
        Ok(format!("Ticked off {}.", item.text))
    }

    #[tool(
        description = "Remove an item from a list. item is its number from list_items (e.g. \"2\") or its text."
    )]
    async fn remove_item(&self, Parameters(args): Parameters<ItemArgs>) -> Reply {
        let list = self.resolve_list(&args.list).await?;
        let item = self.resolve_item(&list, &args.item).await?;
        store::delete_item(&self.pool, &item.id)
            .await
            .map_err(internal)?;
        Ok(format!("Removed {} from {}.", item.text, list.name))
    }
}

/// "Shopping: 1. eggs, 2. bread (due Fri 5 Dec). Done: milk."
/// Open items are numbered first (the same numbers as the default view, which
/// `resolve_item` uses); done items follow unnumbered.
fn items_sentence(list: &str, items: &[Item]) -> String {
    if items.is_empty() {
        return format!("{list} is empty.");
    }
    let open: Vec<String> = items
        .iter()
        .filter(|i| !i.done)
        .enumerate()
        .map(|(n, item)| {
            let due = item.due_date.as_deref().map(due_suffix).unwrap_or_default();
            format!("{}. {}{due}", n + 1, item.text)
        })
        .collect();
    let done: Vec<&str> = items
        .iter()
        .filter(|i| i.done)
        .map(|i| i.text.as_str())
        .collect();
    let mut s = if open.is_empty() {
        format!("{list} has nothing open.")
    } else {
        format!("{list}: {}", open.join(", "))
    };
    if !done.is_empty() {
        if !open.is_empty() {
            s.push('.');
        }
        s.push_str(&format!(" Done: {}.", done.join(", ")));
    }
    s
}

/// "Created the Shopping list." — without doubling "list" when the name already ends in it.
fn created_sentence(name: &str) -> String {
    let ends_in_list = name
        .split_whitespace()
        .last()
        .is_some_and(|w| w.eq_ignore_ascii_case("list"));
    if ends_in_list {
        format!("Created the {name}.")
    } else {
        format!("Created the {name} list.")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn due_suffix_formats_short_date() {
        assert_eq!(due_suffix("2025-12-05"), " (due Fri 5 Dec)");
    }

    #[test]
    fn parse_due_rejects_words() {
        assert!(parse_due(Some("Friday")).is_err());
        assert_eq!(parse_due(Some(" ")).unwrap(), None);
        assert_eq!(
            parse_due(Some("2026-12-05")).unwrap().as_deref(),
            Some("2026-12-05")
        );
    }

    #[test]
    fn created_sentence_avoids_list_list() {
        assert_eq!(created_sentence("Shopping"), "Created the Shopping list.");
        assert_eq!(
            created_sentence("Shopping list"),
            "Created the Shopping list."
        );
    }
}
