//! People and gift ideas. Same conventions as `store`: every write takes the next global
//! `rev` inside a `BEGIN IMMEDIATE` transaction, deletes are tombstones.

use anyhow::{Result, anyhow};
use chrono::NaiveDate;
use serde::{Deserialize, Serialize};
use sqlx::{Row, SqlitePool, sqlite::SqliteRow};

use crate::matching::{Match, find_in, normalise};
use crate::store::{new_id, next_rev, now_ms};

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Person {
    pub id: String,
    pub name: String,
    pub nicknames: Vec<String>,
    pub relationship: Option<String>,
    pub birthday_month: Option<i64>,
    pub birthday_day: Option<i64>,
    pub birthday_year: Option<i64>,
    pub notes: Option<String>,
    pub rev: i64,
    pub created_at: i64,
    pub updated_at: i64,
    pub deleted_at: Option<i64>,
    /// Set on a tombstone left by a sync merge: the id of the surviving row.
    #[serde(default)]
    pub merged_into: Option<String>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct GiftIdea {
    pub id: String,
    pub person_id: String,
    pub idea: String,
    pub notes: Option<String>,
    pub bought: bool,
    pub rev: i64,
    pub created_at: i64,
    pub updated_at: i64,
    pub deleted_at: Option<i64>,
}

#[derive(Debug, Default)]
pub struct NewPerson {
    pub name: String,
    pub relationship: Option<String>,
    pub nicknames: Vec<String>,
    /// `MM-DD` or `YYYY-MM-DD`.
    pub birthday: Option<String>,
    pub notes: Option<String>,
}

/// `None` leaves a field alone; `Some("")` clears an optional field.
#[derive(Debug, Default)]
pub struct PersonPatch {
    pub name: Option<String>,
    pub relationship: Option<String>,
    pub nicknames: Option<Vec<String>>,
    pub birthday: Option<String>,
    pub notes: Option<String>,
}

#[derive(Debug, PartialEq)]
pub enum UpdateOutcome {
    Updated(Person),
    /// Another live person already has the new name.
    Clash(Person),
}

/// Name key for people: lowercase, punctuation dropped, spaces collapsed. Unlike
/// `matching::key` it keeps a trailing "list" ("Kate List" is not "Kate").
pub fn person_key(s: &str) -> String {
    let cleaned: String = s
        .chars()
        .filter_map(|c| {
            if c.is_alphanumeric() {
                Some(c.to_lowercase().collect::<String>())
            } else if c.is_whitespace() {
                Some(" ".to_string())
            } else {
                None
            }
        })
        .collect();
    cleaned.split_whitespace().collect::<Vec<_>>().join(" ")
}

#[derive(Debug, PartialEq)]
pub enum AddOutcome {
    Added(Person),
    Exists(Person),
}

const MONTHS: [&str; 12] = [
    "January",
    "February",
    "March",
    "April",
    "May",
    "June",
    "July",
    "August",
    "September",
    "October",
    "November",
    "December",
];

/// Parses `MM-DD` or `YYYY-MM-DD` into (year, month, day), checking the real calendar.
/// Without a year, 29 Feb is allowed.
pub fn parse_birthday(s: &str) -> Result<(Option<i64>, i64, i64)> {
    let bad = || anyhow!("birthday must be MM-DD or YYYY-MM-DD");
    let parts: Vec<&str> = s.trim().split('-').collect();
    let num = |p: &str| p.parse::<u32>().map_err(|_| bad());
    let (year, month, day) = match parts.as_slice() {
        [m, d] => (None, num(m)?, num(d)?),
        [y, m, d] if y.len() == 4 => (Some(num(y)?), num(m)?, num(d)?),
        _ => return Err(bad()),
    };
    // A leap year stands in when there is no year, so 29 Feb is valid.
    let check_year = year.map_or(2000, |y| y as i32);
    NaiveDate::from_ymd_opt(check_year, month, day).ok_or_else(bad)?;
    Ok((year.map(i64::from), i64::from(month), i64::from(day)))
}

/// "14 March", or "14 March 1990" when the year is known.
pub fn spoken_birthday(month: i64, day: i64, year: Option<i64>) -> String {
    let name = MONTHS.get((month - 1) as usize).copied().unwrap_or("?");
    match year {
        Some(y) => format!("{day} {name} {y}"),
        None => format!("{day} {name}"),
    }
}

/// A person's spoken birthday, if they have one.
pub fn person_birthday(p: &Person) -> Option<String> {
    match (p.birthday_month, p.birthday_day) {
        (Some(m), Some(d)) => Some(spoken_birthday(m, d, p.birthday_year)),
        _ => None,
    }
}

struct Label<'a> {
    person: &'a Person,
    text: &'a str,
}

/// Resolves a spoken person. A leading "my " is dropped. Names and nicknames are matched
/// first (exact, whole-word, typo; names before nicknames at each step); only if nothing
/// matches is `relationship` tried, by exact normalised match. More than one hit at the
/// deciding step is `Ambiguous`.
pub fn resolve_person<'a>(query: &str, people: &'a [Person]) -> Match<&'a Person> {
    let trimmed = query.trim();
    let q = match trimmed.get(..3) {
        Some(prefix) if prefix.eq_ignore_ascii_case("my ") => &trimmed[3..],
        _ => trimmed,
    };
    let names: Vec<Label> = people
        .iter()
        .map(|p| Label {
            person: p,
            text: &p.name,
        })
        .collect();
    let nicks: Vec<Label> = people
        .iter()
        .flat_map(|p| {
            p.nicknames.iter().map(move |n| Label {
                person: p,
                text: n.as_str(),
            })
        })
        .collect();
    // Exact matches first, with the people key (which keeps a trailing "list").
    let exact = person_key(q);
    if !exact.is_empty() {
        for pool in [&names, &nicks] {
            let m = unique_people(
                pool.iter()
                    .filter(|l| person_key(l.text) == exact)
                    .map(|l| l.person),
            );
            if !matches!(m, Match::None) {
                return m;
            }
        }
    }
    match find_in(q, &[&names, &nicks], |l| l.text) {
        Match::One(l) => return Match::One(l.person),
        Match::Ambiguous(hits) => return unique_people(hits.into_iter().map(|l| l.person)),
        Match::None => {}
    }
    let want = normalise(q);
    if want.is_empty() {
        return Match::None;
    }
    unique_people(people.iter().filter(|p| {
        p.relationship
            .as_deref()
            .is_some_and(|r| normalise(r) == want)
    }))
}

fn unique_people<'a>(hits: impl Iterator<Item = &'a Person>) -> Match<&'a Person> {
    let mut out: Vec<&Person> = Vec::new();
    for p in hits {
        if !out.iter().any(|o| o.id == p.id) {
            out.push(p);
        }
    }
    match out.len() {
        0 => Match::None,
        1 => Match::One(out[0]),
        _ => Match::Ambiguous(out),
    }
}

pub(crate) fn person_from(r: &SqliteRow) -> Person {
    let nicknames: String = r.get("nicknames");
    Person {
        id: r.get("id"),
        name: r.get("name"),
        nicknames: serde_json::from_str(&nicknames).unwrap_or_default(),
        relationship: r.get("relationship"),
        birthday_month: r.get("birthday_month"),
        birthday_day: r.get("birthday_day"),
        birthday_year: r.get("birthday_year"),
        notes: r.get("notes"),
        rev: r.get("rev"),
        created_at: r.get("created_at"),
        updated_at: r.get("updated_at"),
        deleted_at: r.get("deleted_at"),
        merged_into: r.get("merged_into"),
    }
}

pub(crate) fn gift_from(r: &SqliteRow) -> GiftIdea {
    GiftIdea {
        id: r.get("id"),
        person_id: r.get("person_id"),
        idea: r.get("idea"),
        notes: r.get("notes"),
        bought: r.get::<i64, _>("bought") != 0,
        rev: r.get("rev"),
        created_at: r.get("created_at"),
        updated_at: r.get("updated_at"),
        deleted_at: r.get("deleted_at"),
    }
}

pub(crate) fn clean_nicknames(nicknames: &[String]) -> Vec<String> {
    nicknames
        .iter()
        .map(|n| n.trim().to_string())
        .filter(|n| !n.is_empty())
        .collect()
}

pub(crate) fn blank_to_none(s: Option<String>) -> Option<String> {
    s.map(|s| s.trim().to_string()).filter(|s| !s.is_empty())
}

pub(crate) async fn write_person(
    tx: &mut sqlx::Transaction<'_, sqlx::Sqlite>,
    p: &Person,
) -> Result<()> {
    sqlx::query(
        "INSERT INTO people (id, name, nicknames, relationship, birthday_month, birthday_day,
                             birthday_year, notes, rev, created_at, updated_at, deleted_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL)
         ON CONFLICT(id) DO UPDATE SET name = excluded.name, nicknames = excluded.nicknames,
            relationship = excluded.relationship, birthday_month = excluded.birthday_month,
            birthday_day = excluded.birthday_day, birthday_year = excluded.birthday_year,
            notes = excluded.notes, rev = excluded.rev, updated_at = excluded.updated_at",
    )
    .bind(&p.id)
    .bind(&p.name)
    .bind(serde_json::to_string(&p.nicknames)?)
    .bind(&p.relationship)
    .bind(p.birthday_month)
    .bind(p.birthday_day)
    .bind(p.birthday_year)
    .bind(&p.notes)
    .bind(p.rev)
    .bind(p.created_at)
    .bind(p.updated_at)
    .execute(&mut **tx)
    .await?;
    Ok(())
}

pub(crate) async fn live_person_rows(
    tx: &mut sqlx::Transaction<'_, sqlx::Sqlite>,
) -> Result<Vec<Person>> {
    let rows =
        sqlx::query("SELECT * FROM people WHERE deleted_at IS NULL ORDER BY created_at, rowid")
            .fetch_all(&mut **tx)
            .await?;
    Ok(rows.iter().map(person_from).collect())
}

pub async fn add_person(pool: &SqlitePool, new: NewPerson) -> Result<AddOutcome> {
    let name = new.name.trim().to_string();
    if name.is_empty() {
        return Err(anyhow!("A person needs a name."));
    }
    let birthday = match new
        .birthday
        .as_deref()
        .map(str::trim)
        .filter(|b| !b.is_empty())
    {
        Some(b) => Some(parse_birthday(b)?),
        None => None,
    };
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await?;
    let k = person_key(&name);
    if let Some(existing) = live_person_rows(&mut tx)
        .await?
        .into_iter()
        .find(|p| person_key(&p.name) == k)
    {
        return Ok(AddOutcome::Exists(existing));
    }
    let rev = next_rev(&mut tx).await?;
    let now = now_ms();
    let person = Person {
        id: new_id(),
        name,
        nicknames: clean_nicknames(&new.nicknames),
        relationship: blank_to_none(new.relationship),
        birthday_month: birthday.map(|b| b.1),
        birthday_day: birthday.map(|b| b.2),
        birthday_year: birthday.and_then(|b| b.0),
        notes: blank_to_none(new.notes),
        rev,
        created_at: now,
        updated_at: now,
        deleted_at: None,
        merged_into: None,
    };
    write_person(&mut tx, &person).await?;
    tx.commit().await?;
    Ok(AddOutcome::Added(person))
}

pub async fn update_person(
    pool: &SqlitePool,
    id: &str,
    patch: PersonPatch,
) -> Result<UpdateOutcome> {
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await?;
    let row = sqlx::query("SELECT * FROM people WHERE id = ? AND deleted_at IS NULL")
        .bind(id)
        .fetch_optional(&mut *tx)
        .await?
        .ok_or_else(|| anyhow!("unknown person {id}"))?;
    let mut p = person_from(&row);
    if let Some(name) = patch.name {
        let name = name.trim();
        if name.is_empty() {
            return Err(anyhow!("A person needs a name."));
        }
        let k = person_key(name);
        if let Some(other) = live_person_rows(&mut tx)
            .await?
            .into_iter()
            .find(|o| o.id != p.id && person_key(&o.name) == k)
        {
            return Ok(UpdateOutcome::Clash(other));
        }
        p.name = name.to_string();
    }
    if let Some(r) = patch.relationship {
        p.relationship = blank_to_none(Some(r));
    }
    if let Some(n) = patch.nicknames {
        p.nicknames = clean_nicknames(&n);
    }
    if let Some(n) = patch.notes {
        p.notes = blank_to_none(Some(n));
    }
    if let Some(b) = patch.birthday {
        match b.trim() {
            "" => {
                p.birthday_month = None;
                p.birthday_day = None;
                p.birthday_year = None;
            }
            b => {
                let (y, m, d) = parse_birthday(b)?;
                p.birthday_year = y;
                p.birthday_month = Some(m);
                p.birthday_day = Some(d);
            }
        }
    }
    p.rev = next_rev(&mut tx).await?;
    p.updated_at = now_ms();
    write_person(&mut tx, &p).await?;
    tx.commit().await?;
    Ok(UpdateOutcome::Updated(p))
}

pub async fn live_people(pool: &SqlitePool) -> Result<Vec<Person>> {
    let rows =
        sqlx::query("SELECT * FROM people WHERE deleted_at IS NULL ORDER BY created_at, rowid")
            .fetch_all(pool)
            .await?;
    Ok(rows.iter().map(person_from).collect())
}

/// Tombstones the person and their live gift ideas, and unlinks their live facts
/// (`person_id` set to null). Every changed row gets its own rev.
pub async fn delete_person(pool: &SqlitePool, id: &str) -> Result<()> {
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await?;
    let exists: Option<i64> =
        sqlx::query_scalar("SELECT 1 FROM people WHERE id = ? AND deleted_at IS NULL")
            .bind(id)
            .fetch_optional(&mut *tx)
            .await?;
    if exists.is_none() {
        return Err(anyhow!("unknown person {id}"));
    }
    delete_person_in(&mut tx, id).await?;
    tx.commit().await?;
    Ok(())
}

/// The body of `delete_person` inside the caller's transaction; the person must be live.
pub(crate) async fn delete_person_in(
    tx: &mut sqlx::Transaction<'_, sqlx::Sqlite>,
    id: &str,
) -> Result<()> {
    let now = now_ms();
    let gift_ids: Vec<String> = sqlx::query_scalar(
        "SELECT id FROM gift_ideas WHERE person_id = ? AND deleted_at IS NULL ORDER BY created_at, rowid",
    )
    .bind(id)
    .fetch_all(&mut **tx)
    .await?;
    for gid in gift_ids {
        let rev = next_rev(tx).await?;
        sqlx::query("UPDATE gift_ideas SET deleted_at = ?, updated_at = ?, rev = ? WHERE id = ?")
            .bind(now)
            .bind(now)
            .bind(rev)
            .bind(gid)
            .execute(&mut **tx)
            .await?;
    }
    let fact_ids: Vec<String> = sqlx::query_scalar(
        "SELECT id FROM facts WHERE person_id = ? AND deleted_at IS NULL ORDER BY created_at, rowid",
    )
    .bind(id)
    .fetch_all(&mut **tx)
    .await?;
    for fid in fact_ids {
        let rev = next_rev(tx).await?;
        sqlx::query("UPDATE facts SET person_id = NULL, updated_at = ?, rev = ? WHERE id = ?")
            .bind(now)
            .bind(rev)
            .bind(fid)
            .execute(&mut **tx)
            .await?;
    }
    let reminder_ids: Vec<String> = sqlx::query_scalar(
        "SELECT id FROM reminders WHERE person_id = ? AND deleted_at IS NULL ORDER BY created_at, rowid",
    )
    .bind(id)
    .fetch_all(&mut **tx)
    .await?;
    for rid in reminder_ids {
        let rev = next_rev(tx).await?;
        sqlx::query("UPDATE reminders SET person_id = NULL, updated_at = ?, rev = ? WHERE id = ?")
            .bind(now)
            .bind(rev)
            .bind(rid)
            .execute(&mut **tx)
            .await?;
    }
    let rev = next_rev(tx).await?;
    sqlx::query("UPDATE people SET deleted_at = ?, updated_at = ?, rev = ? WHERE id = ?")
        .bind(now)
        .bind(now)
        .bind(rev)
        .bind(id)
        .execute(&mut **tx)
        .await?;
    Ok(())
}

pub async fn add_gift_idea(
    pool: &SqlitePool,
    person_id: &str,
    idea: &str,
    notes: Option<&str>,
) -> Result<GiftIdea> {
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await?;
    let live: Option<i64> =
        sqlx::query_scalar("SELECT 1 FROM people WHERE id = ? AND deleted_at IS NULL")
            .bind(person_id)
            .fetch_optional(&mut *tx)
            .await?;
    if live.is_none() {
        return Err(anyhow!("unknown person {person_id}"));
    }
    let rev = next_rev(&mut tx).await?;
    let now = now_ms();
    let gift = GiftIdea {
        id: new_id(),
        person_id: person_id.to_string(),
        idea: idea.to_string(),
        notes: notes.map(str::to_string),
        bought: false,
        rev,
        created_at: now,
        updated_at: now,
        deleted_at: None,
    };
    sqlx::query(
        "INSERT INTO gift_ideas (id, person_id, idea, notes, bought, rev, created_at, updated_at, deleted_at)
         VALUES (?, ?, ?, ?, 0, ?, ?, ?, NULL)",
    )
    .bind(&gift.id)
    .bind(&gift.person_id)
    .bind(&gift.idea)
    .bind(&gift.notes)
    .bind(gift.rev)
    .bind(gift.created_at)
    .bind(gift.updated_at)
    .execute(&mut *tx)
    .await?;
    tx.commit().await?;
    Ok(gift)
}

/// Live gift ideas for a person in creation order; bought ones only when asked.
pub async fn gift_ideas(
    pool: &SqlitePool,
    person_id: &str,
    include_bought: bool,
) -> Result<Vec<GiftIdea>> {
    let rows = sqlx::query(
        "SELECT * FROM gift_ideas WHERE person_id = ? AND deleted_at IS NULL AND (? OR bought = 0)
         ORDER BY created_at, rowid",
    )
    .bind(person_id)
    .bind(include_bought)
    .fetch_all(pool)
    .await?;
    Ok(rows.iter().map(gift_from).collect())
}

pub async fn set_bought(pool: &SqlitePool, id: &str, bought: bool) -> Result<GiftIdea> {
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await?;
    let live: Option<i64> =
        sqlx::query_scalar("SELECT 1 FROM gift_ideas WHERE id = ? AND deleted_at IS NULL")
            .bind(id)
            .fetch_optional(&mut *tx)
            .await?;
    if live.is_none() {
        return Err(anyhow!("unknown gift idea {id}"));
    }
    let rev = next_rev(&mut tx).await?;
    sqlx::query("UPDATE gift_ideas SET bought = ?, rev = ?, updated_at = ? WHERE id = ?")
        .bind(bought)
        .bind(rev)
        .bind(now_ms())
        .bind(id)
        .execute(&mut *tx)
        .await?;
    let row = sqlx::query("SELECT * FROM gift_ideas WHERE id = ?")
        .bind(id)
        .fetch_one(&mut *tx)
        .await?;
    tx.commit().await?;
    Ok(gift_from(&row))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::db::open_memory_db;
    use crate::matching::Match;

    fn new(name: &str) -> NewPerson {
        NewPerson {
            name: name.to_string(),
            relationship: None,
            nicknames: vec![],
            birthday: None,
            notes: None,
        }
    }

    async fn added(pool: &sqlx::SqlitePool, p: NewPerson) -> Person {
        match add_person(pool, p).await.unwrap() {
            AddOutcome::Added(p) => p,
            AddOutcome::Exists(p) => panic!("unexpected exists {}", p.name),
        }
    }

    fn person(name: &str, rel: Option<&str>, nicks: &[&str]) -> Person {
        Person {
            id: name.to_string(),
            name: name.to_string(),
            nicknames: nicks.iter().map(|s| s.to_string()).collect(),
            relationship: rel.map(str::to_string),
            birthday_month: None,
            birthday_day: None,
            birthday_year: None,
            notes: None,
            rev: 0,
            created_at: 0,
            updated_at: 0,
            deleted_at: None,
            merged_into: None,
        }
    }

    #[test]
    fn parse_birthday_accepts_both_forms() {
        assert_eq!(parse_birthday("03-14").unwrap(), (None, 3, 14));
        assert_eq!(parse_birthday("1990-07-02").unwrap(), (Some(1990), 7, 2));
        assert_eq!(parse_birthday("02-29").unwrap(), (None, 2, 29));
        assert_eq!(parse_birthday(" 12-25 ").unwrap(), (None, 12, 25));
    }

    #[test]
    fn parse_birthday_rejects_13_40() {
        assert!(parse_birthday("13-40").is_err());
        assert!(parse_birthday("02-30").is_err());
        assert!(parse_birthday("2023-02-29").is_err());
        assert!(parse_birthday("14 March").is_err());
        assert!(parse_birthday("").is_err());
    }

    #[test]
    fn spoken_birthday_format() {
        assert_eq!(spoken_birthday(3, 14, None), "14 March");
        assert_eq!(spoken_birthday(3, 14, Some(1990)), "14 March 1990");
    }

    #[test]
    fn resolve_strips_my_and_matches_relationship() {
        let people = vec![
            person("Jean", Some("mum"), &[]),
            person("Kate", Some("sister"), &["Kit"]),
        ];
        assert!(matches!(resolve_person("my mum", &people), Match::One(p) if p.name == "Jean"));
        assert!(matches!(resolve_person("My Sister", &people), Match::One(p) if p.name == "Kate"));
        assert!(matches!(resolve_person("kit", &people), Match::One(p) if p.name == "Kate"));
        assert!(matches!(resolve_person("my dad", &people), Match::None));
        assert!(matches!(resolve_person("my", &people), Match::None));
    }

    #[test]
    fn resolve_ambiguous_relationship() {
        let people = vec![
            person("Jean", Some("mum"), &[]),
            person("Pat", Some("mum"), &[]),
        ];
        match resolve_person("my mum", &people) {
            Match::Ambiguous(hits) => {
                let names: Vec<&str> = hits.iter().map(|p| p.name.as_str()).collect();
                assert_eq!(names, ["Jean", "Pat"]);
            }
            _ => panic!("expected ambiguous"),
        }
    }

    #[test]
    fn resolve_one_person_with_two_matching_nicknames_is_not_ambiguous() {
        let people = vec![person("Katherine", None, &["Kate Brown", "Kate Green"])];
        assert!(matches!(resolve_person("kate", &people), Match::One(_)));
    }

    #[tokio::test]
    async fn add_person_dedupes_by_normalised_name_and_round_trips() {
        let pool = open_memory_db().await.unwrap();
        let mut n = new("Kate");
        n.nicknames = vec!["Kit".into()];
        n.birthday = Some("03-14".into());
        n.relationship = Some("sister".into());
        let kate = added(&pool, n).await;
        assert_eq!(kate.birthday_month, Some(3));
        assert_eq!(kate.birthday_day, Some(14));
        assert_eq!(kate.birthday_year, None);
        assert!(matches!(
            add_person(&pool, new("  kate ")).await.unwrap(),
            AddOutcome::Exists(p) if p.id == kate.id
        ));
        let live = live_people(&pool).await.unwrap();
        assert_eq!(live, vec![kate.clone()]);
        let json = serde_json::to_value(&kate).unwrap();
        assert_eq!(json["nicknames"], serde_json::json!(["Kit"]));
    }

    #[tokio::test]
    async fn update_person_patch_semantics() {
        let pool = open_memory_db().await.unwrap();
        let mut n = new("Kate");
        n.birthday = Some("1990-03-14".into());
        n.notes = Some("hi".into());
        let kate = added(&pool, n).await;
        let patch = PersonPatch {
            birthday: Some(String::new()),
            relationship: Some("sister".into()),
            ..Default::default()
        };
        let UpdateOutcome::Updated(p) = update_person(&pool, &kate.id, patch).await.unwrap() else {
            panic!("clash")
        };
        assert_eq!(
            (p.birthday_month, p.birthday_day, p.birthday_year),
            (None, None, None)
        );
        assert_eq!(p.relationship.as_deref(), Some("sister"));
        assert_eq!(p.notes.as_deref(), Some("hi"));
        assert!(p.rev > kate.rev);
        let bad = PersonPatch {
            name: Some(" ".into()),
            ..Default::default()
        };
        assert!(update_person(&pool, &kate.id, bad).await.is_err());
        assert!(
            update_person(&pool, "nope", PersonPatch::default())
                .await
                .is_err()
        );
    }

    #[tokio::test]
    async fn gift_idea_add_list_mark_bought() {
        let pool = open_memory_db().await.unwrap();
        let kate = added(&pool, new("Kate")).await;
        let a = add_gift_idea(&pool, &kate.id, "scarf", None).await.unwrap();
        let b = add_gift_idea(&pool, &kate.id, "book", Some("novel"))
            .await
            .unwrap();
        assert!(!a.bought);
        let ideas = gift_ideas(&pool, &kate.id, false).await.unwrap();
        assert_eq!(
            ideas.iter().map(|i| i.idea.as_str()).collect::<Vec<_>>(),
            ["scarf", "book"]
        );
        let bought = set_bought(&pool, &a.id, true).await.unwrap();
        assert!(bought.bought && bought.rev > b.rev);
        assert_eq!(gift_ideas(&pool, &kate.id, false).await.unwrap().len(), 1);
        assert_eq!(gift_ideas(&pool, &kate.id, true).await.unwrap().len(), 2);
        assert!(add_gift_idea(&pool, "nope", "x", None).await.is_err());
    }

    #[tokio::test]
    async fn delete_person_cascades_gift_ideas_and_unlinks_facts() {
        let pool = open_memory_db().await.unwrap();
        let kate = added(&pool, new("Kate")).await;
        let sam = added(&pool, new("Sam")).await;
        let g1 = add_gift_idea(&pool, &kate.id, "scarf", None).await.unwrap();
        let g2 = add_gift_idea(&pool, &kate.id, "book", None).await.unwrap();
        let other = add_gift_idea(&pool, &sam.id, "hat", None).await.unwrap();
        sqlx::query(
            "INSERT INTO facts (id, key, value, person_id, source, pinned, rev, created_at, updated_at)
             VALUES ('f1', 'kate_shoe_size', '6', ?, 'said', 0, 1, 0, 0)",
        )
        .bind(&kate.id)
        .execute(&pool)
        .await
        .unwrap();
        delete_person(&pool, &kate.id).await.unwrap();

        let rows = sqlx::query_as::<_, (String, i64, Option<i64>)>(
            "SELECT id, rev, deleted_at FROM gift_ideas WHERE person_id = ?",
        )
        .bind(&kate.id)
        .fetch_all(&pool)
        .await
        .unwrap();
        assert_eq!(rows.len(), 2);
        assert!(rows.iter().all(|r| r.2.is_some()));
        let (person_rev, person_deleted): (i64, Option<i64>) =
            sqlx::query_as("SELECT rev, deleted_at FROM people WHERE id = ?")
                .bind(&kate.id)
                .fetch_one(&pool)
                .await
                .unwrap();
        assert!(person_deleted.is_some());
        let (fact_person, fact_rev, fact_deleted): (Option<String>, i64, Option<i64>) =
            sqlx::query_as("SELECT person_id, rev, deleted_at FROM facts WHERE id = 'f1'")
                .bind(&kate.id)
                .fetch_one(&pool)
                .await
                .unwrap();
        assert_eq!(fact_person, None);
        assert_eq!(fact_deleted, None);
        let mut revs = vec![person_rev, fact_rev, rows[0].1, rows[1].1];
        assert!(revs.iter().all(|r| *r > g2.rev.max(g1.rev).max(other.rev)));
        revs.sort();
        revs.dedup();
        assert_eq!(revs.len(), 4, "each change has its own rev");

        // Sam's gift idea is untouched; Kate is gone from live people.
        assert_eq!(gift_ideas(&pool, &sam.id, false).await.unwrap().len(), 1);
        assert_eq!(live_people(&pool).await.unwrap().len(), 1);
        assert!(delete_person(&pool, &kate.id).await.is_err());
    }

    #[tokio::test]
    async fn update_person_rename_clash_rejected_in_store() {
        let pool = open_memory_db().await.unwrap();
        let kate = added(&pool, new("Kate")).await;
        let sam = added(&pool, new("Sam")).await;
        let patch = PersonPatch {
            name: Some(" kate ".into()),
            ..Default::default()
        };
        match update_person(&pool, &sam.id, patch).await.unwrap() {
            UpdateOutcome::Clash(p) => assert_eq!(p.id, kate.id),
            _ => panic!("expected clash"),
        }
        let live = live_people(&pool).await.unwrap();
        assert_eq!(live[1], sam, "nothing written on clash");
        // Renaming to its own name is fine.
        let same = PersonPatch {
            name: Some("SAM".into()),
            ..Default::default()
        };
        assert!(matches!(
            update_person(&pool, &sam.id, same).await.unwrap(),
            UpdateOutcome::Updated(_)
        ));
    }

    #[tokio::test]
    async fn kate_list_does_not_clash_with_kate() {
        let pool = open_memory_db().await.unwrap();
        let kate = added(&pool, new("Kate")).await;
        let kl = added(&pool, new("Kate List")).await;
        assert_ne!(kate.id, kl.id);
        let people = live_people(&pool).await.unwrap();
        assert!(matches!(resolve_person("Kate List", &people), Match::One(p) if p.id == kl.id));
        assert!(matches!(resolve_person("kate", &people), Match::One(p) if p.id == kate.id));
    }
}
