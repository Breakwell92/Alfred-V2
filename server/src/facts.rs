//! Memory facts: one live fact per key, with the last few replaced values kept as history.
//! Same conventions as `store`: writes take the next global `rev`, deletes are tombstones.

use anyhow::Result;
use chrono::DateTime;
use serde::{Deserialize, Serialize};
use sqlx::{Row, Sqlite, SqlitePool, Transaction, sqlite::SqliteRow};

use crate::store::{new_id, next_rev, now_ms};

/// Previous values kept per fact.
const HISTORY_LIMIT: i64 = 5;

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Fact {
    pub id: String,
    pub key: String,
    pub value: String,
    pub person_id: Option<String>,
    /// "said" or "extracted".
    pub source: String,
    pub pinned: bool,
    pub rev: i64,
    pub created_at: i64,
    pub updated_at: i64,
    pub deleted_at: Option<i64>,
    /// Set on a tombstone left by a sync merge: the id of the surviving row.
    #[serde(default)]
    pub merged_into: Option<String>,
}

#[derive(Clone, Debug, PartialEq)]
pub struct HistoryEntry {
    pub value: String,
    pub source: String,
    pub replaced_at: i64,
}

impl HistoryEntry {
    /// "3 Nov" (UTC).
    pub fn spoken_date(&self) -> String {
        DateTime::from_timestamp_millis(self.replaced_at)
            .map(|d| d.format("%-d %b").to_string())
            .unwrap_or_default()
    }
}

#[derive(Debug, PartialEq)]
pub enum UpsertOutcome {
    Created(Fact),
    Updated(Fact),
    /// Nothing differed: no rev, no history.
    Unchanged(Fact),
}

/// snake_case key: lowercase, runs of non-alphanumerics become one `_`, ends trimmed.
pub fn normalise_key(s: &str) -> String {
    let mut out = String::new();
    for c in strip_possessives(s).chars() {
        if c.is_alphanumeric() {
            out.extend(c.to_lowercase());
        } else if !out.is_empty() && !out.ends_with('_') {
            out.push('_');
        }
    }
    out.trim_end_matches('_').to_string()
}

/// Drops apostrophes and a possessive "s" after them: "Kate's shoe size" -> "Kate shoe size".
fn strip_possessives(s: &str) -> String {
    let chars: Vec<char> = s.chars().collect();
    let mut out = String::new();
    let mut i = 0;
    while i < chars.len() {
        let c = chars[i];
        if c == '\'' || c == '\u{2019}' {
            let s_follows = matches!(chars.get(i + 1), Some('s' | 'S'))
                && !chars.get(i + 2).is_some_and(|c| c.is_alphanumeric());
            i += if s_follows { 2 } else { 1 };
        } else {
            out.push(c);
            i += 1;
        }
    }
    out
}

pub(crate) fn fact_from(r: &SqliteRow) -> Fact {
    Fact {
        id: r.get("id"),
        key: r.get("key"),
        value: r.get("value"),
        person_id: r.get("person_id"),
        source: r.get("source"),
        pinned: r.get::<i64, _>("pinned") != 0,
        rev: r.get("rev"),
        created_at: r.get("created_at"),
        updated_at: r.get("updated_at"),
        deleted_at: r.get("deleted_at"),
        merged_into: r.get("merged_into"),
    }
}

/// Creates or updates the live fact with this key (normalised here).
///
/// A changed value moves the old value and its source to history (newest 5 kept). A changed
/// source, person or pinned flag with the same value is an update without a history row.
/// `person_id` and `pinned` of `None` keep the current value (new facts: no person, unpinned).
pub async fn upsert_fact(
    tx: &mut Transaction<'_, Sqlite>,
    key: &str,
    value: &str,
    person_id: Option<&str>,
    source: &str,
    pinned: Option<bool>,
) -> Result<UpsertOutcome> {
    let key = normalise_key(key);
    if key.is_empty() {
        anyhow::bail!("fact key is empty");
    }
    let existing = sqlx::query("SELECT * FROM facts WHERE key = ? AND deleted_at IS NULL")
        .bind(&key)
        .fetch_optional(&mut **tx)
        .await?
        .map(|r| fact_from(&r));
    let now = now_ms();
    let Some(mut f) = existing else {
        let f = Fact {
            id: new_id(),
            key,
            value: value.to_string(),
            person_id: person_id.map(str::to_string),
            source: source.to_string(),
            pinned: pinned.unwrap_or(false),
            rev: next_rev(tx).await?,
            created_at: now,
            updated_at: now,
            deleted_at: None,
            merged_into: None,
        };
        sqlx::query(
            "INSERT INTO facts (id, key, value, person_id, source, pinned, rev, created_at, updated_at)
             VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
        )
        .bind(&f.id)
        .bind(&f.key)
        .bind(&f.value)
        .bind(&f.person_id)
        .bind(&f.source)
        .bind(f.pinned)
        .bind(f.rev)
        .bind(f.created_at)
        .bind(f.updated_at)
        .execute(&mut **tx)
        .await?;
        return Ok(UpsertOutcome::Created(f));
    };

    let new_person = person_id
        .map(str::to_string)
        .or_else(|| f.person_id.clone());
    let new_pinned = pinned.unwrap_or(f.pinned);
    let value_changed = f.value != value;
    if !value_changed && f.source == source && f.person_id == new_person && f.pinned == new_pinned {
        return Ok(UpsertOutcome::Unchanged(f));
    }
    if value_changed {
        sqlx::query(
            "INSERT INTO fact_history (fact_id, value, source, replaced_at) VALUES (?, ?, ?, ?)",
        )
        .bind(&f.id)
        .bind(&f.value)
        .bind(&f.source)
        .bind(now)
        .execute(&mut **tx)
        .await?;
        sqlx::query(
            "DELETE FROM fact_history WHERE fact_id = ?1 AND id NOT IN
             (SELECT id FROM fact_history WHERE fact_id = ?1 ORDER BY id DESC LIMIT ?2)",
        )
        .bind(&f.id)
        .bind(HISTORY_LIMIT)
        .execute(&mut **tx)
        .await?;
    }
    f.value = value.to_string();
    f.person_id = new_person;
    f.source = source.to_string();
    f.pinned = new_pinned;
    f.rev = next_rev(tx).await?;
    f.updated_at = now;
    sqlx::query(
        "UPDATE facts SET value = ?, person_id = ?, source = ?, pinned = ?, rev = ?, updated_at = ?
         WHERE id = ?",
    )
    .bind(&f.value)
    .bind(&f.person_id)
    .bind(&f.source)
    .bind(f.pinned)
    .bind(f.rev)
    .bind(f.updated_at)
    .bind(&f.id)
    .execute(&mut **tx)
    .await?;
    Ok(UpsertOutcome::Updated(f))
}

/// Tombstones the live fact with this key; false when there is none.
pub async fn forget_fact(pool: &SqlitePool, key: &str) -> Result<bool> {
    let key = normalise_key(key);
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await?;
    let id: Option<String> =
        sqlx::query_scalar("SELECT id FROM facts WHERE key = ? AND deleted_at IS NULL")
            .bind(&key)
            .fetch_optional(&mut *tx)
            .await?;
    let Some(id) = id else {
        return Ok(false);
    };
    let rev = next_rev(&mut tx).await?;
    let now = now_ms();
    sqlx::query("UPDATE facts SET deleted_at = ?, updated_at = ?, rev = ? WHERE id = ?")
        .bind(now)
        .bind(now)
        .bind(rev)
        .bind(&id)
        .execute(&mut *tx)
        .await?;
    tx.commit().await?;
    Ok(true)
}

/// Live facts, oldest first.
pub async fn live_facts(pool: &SqlitePool) -> Result<Vec<Fact>> {
    let rows =
        sqlx::query("SELECT * FROM facts WHERE deleted_at IS NULL ORDER BY created_at, rowid")
            .fetch_all(pool)
            .await?;
    Ok(rows.iter().map(fact_from).collect())
}

fn words(s: &str) -> Vec<String> {
    strip_possessives(s)
        .split(|c: char| !c.is_alphanumeric())
        .filter(|w| !w.is_empty())
        .map(str::to_lowercase)
        .collect()
}

/// Filler words in spoken questions ("what's my car reg?") that would otherwise have to
/// appear in the fact. `s` is what's left of "what's" and similar.
const STOP_WORDS: &[&str] = &[
    "my", "your", "the", "a", "an", "what", "whats", "is", "s", "of",
];

/// The query's words without stop words; all of them if nothing else remains.
fn query_words(query: &str) -> Vec<String> {
    let all = words(query);
    let kept: Vec<String> = all
        .iter()
        .filter(|w| !STOP_WORDS.contains(&w.as_str()))
        .cloned()
        .collect();
    if kept.is_empty() { all } else { kept }
}

/// An exact (normalised) key match alone, else live facts where every word of the query
/// (stop words aside) is a whole word of the key or value (case-insensitive), newest first,
/// at most 5.
pub async fn search_facts(
    pool: &SqlitePool,
    query: &str,
) -> Result<Vec<(Fact, Vec<HistoryEntry>)>> {
    let all = live_facts(pool).await?;
    let nkey = normalise_key(query);
    let hits: Vec<Fact> = if let Some(f) = all.iter().find(|f| f.key == nkey) {
        vec![f.clone()]
    } else {
        let q = query_words(query);
        let mut hits: Vec<Fact> = if q.is_empty() {
            vec![]
        } else {
            all.into_iter()
                .filter(|f| {
                    let mut have = words(&f.key);
                    have.extend(words(&f.value));
                    q.iter().all(|w| have.contains(w))
                })
                .collect()
        };
        hits.sort_by_key(|f| std::cmp::Reverse(f.updated_at));
        hits.truncate(5);
        hits
    };
    let mut out = Vec::with_capacity(hits.len());
    for f in hits {
        let rows = sqlx::query(
            "SELECT value, source, replaced_at FROM fact_history WHERE fact_id = ? ORDER BY id DESC",
        )
        .bind(&f.id)
        .fetch_all(pool)
        .await?;
        let history = rows
            .iter()
            .map(|r| HistoryEntry {
                value: r.get("value"),
                source: r.get("source"),
                replaced_at: r.get("replaced_at"),
            })
            .collect();
        out.push((f, history));
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::db::open_memory_db;

    async fn put(pool: &SqlitePool, key: &str, value: &str) -> UpsertOutcome {
        let mut tx = pool.begin_with("BEGIN IMMEDIATE").await.unwrap();
        let o = upsert_fact(&mut tx, key, value, None, "said", None)
            .await
            .unwrap();
        tx.commit().await.unwrap();
        o
    }

    #[test]
    fn normalise_key_cases() {
        assert_eq!(normalise_key("Car Reg!"), "car_reg");
        assert_eq!(
            normalise_key("  wifi-password / home "),
            "wifi_password_home"
        );
        assert_eq!(normalise_key("__a__b__"), "a_b");
        assert_eq!(normalise_key("car_reg"), "car_reg");
        assert_eq!(normalise_key("!!!"), "");
    }

    #[test]
    fn possessive_key_normalises_to_kate_shoe_size() {
        assert_eq!(normalise_key("Kate's shoe size"), "kate_shoe_size");
        assert_eq!(normalise_key("Kate\u{2019}s Shoe Size"), "kate_shoe_size");
        assert_eq!(normalise_key("don't"), "dont");
    }

    #[tokio::test]
    async fn recall_with_my_and_what_finds_fact() {
        let pool = open_memory_db().await.unwrap();
        put(&pool, "car_reg", "XY34 ZZZ").await;
        put(&pool, "kate_shoe_size", "6").await;
        for q in [
            "my car reg",
            "What's my car reg?",
            "whats the car reg",
            "what is my car reg",
        ] {
            let hits = search_facts(&pool, q).await.unwrap();
            assert_eq!(hits.len(), 1, "{q}");
            assert_eq!(hits[0].0.key, "car_reg", "{q}");
        }
        let hits = search_facts(&pool, "what is the shoe size of Kate")
            .await
            .unwrap();
        assert_eq!(hits[0].0.key, "kate_shoe_size");
        // Only stop words: the original words are kept, which match nothing here.
        assert!(search_facts(&pool, "what is my").await.unwrap().is_empty());
    }

    #[tokio::test]
    async fn recall_possessive_query_finds_fact() {
        let pool = open_memory_db().await.unwrap();
        put(&pool, "kate_shoe_size", "6").await;
        put(&pool, "note", "Kate's birthday").await;
        let hits = search_facts(&pool, "Kate's shoe size").await.unwrap();
        assert_eq!(hits[0].0.key, "kate_shoe_size");
        let hits = search_facts(&pool, "kate birthday").await.unwrap();
        assert_eq!(hits[0].0.key, "note");
    }

    #[tokio::test]
    async fn upsert_fact_rejects_empty_key() {
        let pool = open_memory_db().await.unwrap();
        let mut tx = pool.begin_with("BEGIN IMMEDIATE").await.unwrap();
        assert!(
            upsert_fact(&mut tx, "!!!", "v", None, "said", None)
                .await
                .is_err()
        );
    }

    #[tokio::test]
    async fn history_capped_at_five() {
        let pool = open_memory_db().await.unwrap();
        for i in 0..8 {
            put(&pool, "car_reg", &format!("v{i}")).await;
        }
        let hits = search_facts(&pool, "car_reg").await.unwrap();
        let (fact, history) = &hits[0];
        assert_eq!(fact.value, "v7");
        let values: Vec<&str> = history.iter().map(|h| h.value.as_str()).collect();
        assert_eq!(values, ["v6", "v5", "v4", "v3", "v2"]);
    }

    #[tokio::test]
    async fn same_value_is_unchanged_no_rev() {
        let pool = open_memory_db().await.unwrap();
        let UpsertOutcome::Created(a) = put(&pool, "car_reg", "AB12").await else {
            panic!()
        };
        let UpsertOutcome::Unchanged(b) = put(&pool, "Car Reg", "AB12").await else {
            panic!("expected unchanged")
        };
        assert_eq!(a.rev, b.rev);
        let hist: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM fact_history")
            .fetch_one(&pool)
            .await
            .unwrap();
        assert_eq!(hist, 0);
    }

    #[tokio::test]
    async fn pin_or_source_change_updates_without_history() {
        let pool = open_memory_db().await.unwrap();
        let UpsertOutcome::Created(a) = put(&pool, "car_reg", "AB12").await else {
            panic!()
        };
        let mut tx = pool.begin_with("BEGIN IMMEDIATE").await.unwrap();
        let UpsertOutcome::Updated(b) =
            upsert_fact(&mut tx, "car_reg", "AB12", None, "said", Some(true))
                .await
                .unwrap()
        else {
            panic!("expected updated")
        };
        let UpsertOutcome::Updated(c) =
            upsert_fact(&mut tx, "car_reg", "AB12", None, "extracted", None)
                .await
                .unwrap()
        else {
            panic!("expected updated")
        };
        tx.commit().await.unwrap();
        assert!(b.rev > a.rev && c.rev > b.rev);
        assert!(c.pinned, "None keeps pinned");
        assert!(
            search_facts(&pool, "car_reg").await.unwrap()[0]
                .1
                .is_empty()
        );
    }

    #[tokio::test]
    async fn search_is_whole_word_and_exact_key_wins() {
        let pool = open_memory_db().await.unwrap();
        put(&pool, "car_reg", "AB12 CDE").await;
        put(&pool, "car", "Ford").await;
        put(&pool, "cart_note", "buy a Cart").await;
        let hits = search_facts(&pool, "car").await.unwrap();
        assert_eq!(hits.len(), 1);
        assert_eq!(hits[0].0.key, "car");
        let hits = search_facts(&pool, "REG").await.unwrap();
        assert_eq!(hits[0].0.key, "car_reg");
        assert!(search_facts(&pool, "ca").await.unwrap().is_empty());
    }

    #[test]
    fn spoken_date_is_utc_day_month() {
        let h = HistoryEntry {
            value: String::new(),
            source: String::new(),
            replaced_at: 1_730_635_200_000,
        };
        assert_eq!(h.spoken_date(), "3 Nov");
    }
}
