use rmcp::handler::server::wrapper::Parameters;
use rmcp::{schemars, tool, tool_router};
use serde::Deserialize;

use super::lists::internal;
use super::{Alfred, Reply};
use crate::facts::{self, UpsertOutcome, normalise_key};

#[derive(Debug, Deserialize, schemars::JsonSchema)]
pub struct RememberArgs {
    /// Short snake_case name for the fact, e.g. "car_reg".
    pub key: String,
    /// The value to remember.
    pub value: String,
    /// Who the fact is about, if it is about another person: a name, nickname or "my sister".
    #[serde(default)]
    pub person: Option<String>,
    /// True only for facts that matter in most conversations. Omit to leave it as it is.
    #[serde(default)]
    pub pinned: Option<bool>,
}

#[derive(Debug, Deserialize, schemars::JsonSchema)]
pub struct RecallArgs {
    /// A fact key (e.g. "car reg") or words to search for in keys and values.
    pub query: String,
}

#[derive(Debug, Deserialize, schemars::JsonSchema)]
pub struct ForgetArgs {
    /// The key of the fact to forget, e.g. "car reg".
    pub key: String,
}

/// "your car reg" from "car_reg".
fn your(key: &str) -> String {
    format!("your {}", key.replace('_', " "))
}

#[tool_router(router = facts_router, vis = "pub(super)")]
impl Alfred {
    #[tool(
        description = "Remember a lasting fact about Dan by key; a new value for an existing key replaces the old one (the old value is kept in history). Example keys: car_reg, home_address, work_address, partner_name, shoe_size, wifi_password_home, doctor_name. Keys are global, so for a fact about another person put the person in the key (e.g. kate_shoe_size) and set person to link it. Reuse an existing key when updating: call list_facts if unsure. Set pinned true only for facts that matter in most conversations (Dan's name, home, key people)."
    )]
    async fn remember_fact(&self, Parameters(args): Parameters<RememberArgs>) -> Reply {
        let key = normalise_key(&args.key);
        if key.is_empty() {
            return Err("I need a name for that fact.".to_string());
        }
        let value = args.value.trim();
        if value.is_empty() {
            return Err("I need a value to remember.".to_string());
        }
        let person_id = match args.person.as_deref().map(str::trim) {
            Some(p) if !p.is_empty() => Some(self.resolve_person(p).await?.id),
            _ => None,
        };
        let mut tx = self
            .pool
            .begin_with("BEGIN IMMEDIATE")
            .await
            .map_err(|e| internal(e.into()))?;
        let outcome = facts::upsert_fact(
            &mut tx,
            &key,
            value,
            person_id.as_deref(),
            "said",
            args.pinned,
        )
        .await
        .map_err(internal)?;
        tx.commit().await.map_err(|e| internal(e.into()))?;
        Ok(match outcome {
            UpsertOutcome::Created(_) => format!("I'll remember {}.", your(&key)),
            UpsertOutcome::Updated(_) => format!("Updated {}.", your(&key)),
            UpsertOutcome::Unchanged(f) => {
                format!("I already have {} as {}.", your(&key), f.value)
            }
        })
    }

    #[tool(
        description = "Look up something Dan asked Alfred to remember. query is a fact key (e.g. \"car reg\") or words to find in keys and values. Returns up to 5 matches, with the previous value when it changed."
    )]
    async fn recall_fact(&self, Parameters(args): Parameters<RecallArgs>) -> Reply {
        let hits = facts::search_facts(&self.pool, &args.query)
            .await
            .map_err(internal)?;
        if hits.is_empty() {
            return Ok(format!(
                "I don't have anything remembered about {}.",
                args.query.trim()
            ));
        }
        let lines: Vec<String> = hits
            .iter()
            .map(|(f, history)| {
                let mut line = format!("{}: {}", f.key, f.value);
                if let Some(h) = history.first() {
                    line.push_str(&format!(" (was {} until {})", h.value, h.spoken_date()));
                }
                line
            })
            .collect();
        Ok(lines.join("\n"))
    }

    #[tool(description = "Forget a remembered fact by its key, e.g. \"car reg\".")]
    async fn forget_fact(&self, Parameters(args): Parameters<ForgetArgs>) -> Reply {
        let key = normalise_key(&args.key);
        if key.is_empty() {
            return Err("I need a name for that fact.".to_string());
        }
        if facts::forget_fact(&self.pool, &key)
            .await
            .map_err(internal)?
        {
            Ok(format!("Forgotten {}.", your(&key)))
        } else {
            Err(format!("I don't have {} remembered.", your(&key)))
        }
    }

    #[tool(description = "List the keys of everything remembered, to reuse an existing key.")]
    async fn list_facts(&self) -> Reply {
        let all = facts::live_facts(&self.pool).await.map_err(internal)?;
        if all.is_empty() {
            return Ok("I haven't remembered anything yet.".to_string());
        }
        let keys: Vec<&str> = all.iter().map(|f| f.key.as_str()).collect();
        Ok(keys.join(", "))
    }
}
