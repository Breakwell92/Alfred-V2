//! Sync of people, gift ideas and facts: applying phone-pushed rows and collecting changes.
//! Same rules as M2's items: arrival order, a new rev per change, tombstones win, and an
//! identical replay changes nothing. The client's `rev`, `created_at` and `updated_at` are
//! ignored; a pushed `deleted_at` only means "delete" and the server stamps its own time.

use anyhow::Result;
use sqlx::{Sqlite, SqlitePool, Transaction};

use crate::facts::{Fact, UpsertOutcome, fact_from, normalise_key, upsert_fact};
use crate::people::{
    GiftIdea, Person, blank_to_none, clean_nicknames, delete_person_in, gift_from,
    live_person_rows, person_from, person_key, write_person,
};
use crate::reminders::{Reminder, reminder_from};
use crate::store::{Applied, Item, List, item_from, list_from, next_rev, now_ms};
use crate::time::{parse_local, parse_naive};
use chrono_tz::Tz;

type Tx<'a> = Transaction<'a, Sqlite>;

/// Everything (tombstones included) with rev > since.
#[derive(Debug)]
pub struct Changes {
    /// Highest rev among the returned rows, or `since` when there are none.
    pub rev: i64,
    pub lists: Vec<List>,
    pub items: Vec<Item>,
    pub people: Vec<Person>,
    pub gift_ideas: Vec<GiftIdea>,
    pub facts: Vec<Fact>,
    pub reminders: Vec<Reminder>,
}

pub async fn changes_since(pool: &SqlitePool, since: i64) -> Result<Changes> {
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await?;
    macro_rules! rows {
        ($table:literal, $from:expr) => {
            sqlx::query(concat!(
                "SELECT * FROM ",
                $table,
                " WHERE rev > ? ORDER BY rev"
            ))
            .bind(since)
            .fetch_all(&mut *tx)
            .await?
            .iter()
            .map($from)
            .collect::<Vec<_>>()
        };
    }
    let lists = rows!("lists", list_from);
    let items = rows!("items", item_from);
    let people = rows!("people", person_from);
    let gift_ideas = rows!("gift_ideas", gift_from);
    let facts = rows!("facts", fact_from);
    let reminders = rows!("reminders", reminder_from);
    tx.commit().await?;
    let rev = lists
        .iter()
        .map(|r| r.rev)
        .chain(items.iter().map(|r| r.rev))
        .chain(people.iter().map(|r| r.rev))
        .chain(gift_ideas.iter().map(|r| r.rev))
        .chain(facts.iter().map(|r| r.rev))
        .chain(reminders.iter().map(|r| r.rev))
        .max()
        .unwrap_or(since);
    Ok(Changes {
        rev,
        lists,
        items,
        people,
        gift_ideas,
        facts,
        reminders,
    })
}

fn same_person(a: &Person, b: &Person) -> bool {
    a.name == b.name
        && a.nicknames == b.nicknames
        && a.relationship == b.relationship
        && a.birthday_month == b.birthday_month
        && a.birthday_day == b.birthday_day
        && a.birthday_year == b.birthday_year
        && a.notes == b.notes
}

async fn insert_person_tombstone(
    tx: &mut Tx<'_>,
    id: &str,
    name: &str,
    merged_into: Option<&str>,
) -> Result<()> {
    let rev = next_rev(tx).await?;
    let now = now_ms();
    sqlx::query(
        "INSERT INTO people (id, name, nicknames, rev, created_at, updated_at, deleted_at, merged_into)
         VALUES (?, ?, '[]', ?, ?, ?, ?, ?)",
    )
    .bind(id)
    .bind(name)
    .bind(rev)
    .bind(now)
    .bind(now)
    .bind(now)
    .bind(merged_into)
    .execute(&mut **tx)
    .await?;
    Ok(())
}

/// `canon` with the pushed person's non-empty fields applied (the name is left alone).
/// A pushed birthday replaces the whole birthday.
fn merge_fields(canon: &Person, p: &Person) -> Person {
    let mut merged = canon.clone();
    if !p.nicknames.is_empty() {
        merged.nicknames = p.nicknames.clone();
    }
    if p.relationship.is_some() {
        merged.relationship = p.relationship.clone();
    }
    if p.notes.is_some() {
        merged.notes = p.notes.clone();
    }
    if p.birthday_month.is_some() {
        merged.birthday_month = p.birthday_month;
        merged.birthday_day = p.birthday_day;
        merged.birthday_year = p.birthday_year;
    }
    merged
}

async fn fetch_person(tx: &mut Tx<'_>, id: &str) -> Result<Person> {
    let row = sqlx::query("SELECT * FROM people WHERE id = ?")
        .bind(id)
        .fetch_one(&mut **tx)
        .await?;
    Ok(person_from(&row))
}

/// Gives a person a new rev without changing its content, so the response carries the
/// server's version (used when a pushed rename is ignored for a clash).
async fn touch_person(tx: &mut Tx<'_>, id: &str) -> Result<()> {
    let rev = next_rev(tx).await?;
    sqlx::query("UPDATE people SET rev = ?, updated_at = ? WHERE id = ?")
        .bind(rev)
        .bind(now_ms())
        .bind(id)
        .execute(&mut **tx)
        .await?;
    Ok(())
}

/// Applies one pushed person. A delete cascades like `people::delete_person`. An edit that
/// renames onto another live person's name is ignored and the server row is re-sent. A new
/// person whose name matches a live person is merged into them (non-empty pushed fields
/// win, the surviving name is kept) and the pushed id is stored as a tombstone with
/// `merged_into` pointing at the survivor, so later references to it are redirected. A
/// later edit of the merged id merges into the survivor the same way (a changed name is a
/// rename, subject to the clash rule), and a later delete deletes the survivor.
pub async fn apply_pushed_person(tx: &mut Tx<'_>, pushed: &Person) -> Result<Applied> {
    let mut p = pushed.clone();
    p.name = p.name.trim().to_string();
    p.nicknames = clean_nicknames(&p.nicknames);
    p.relationship = blank_to_none(p.relationship);
    p.notes = blank_to_none(p.notes);
    let want_deleted = p.deleted_at.is_some();
    p.deleted_at = None;

    let existing = sqlx::query("SELECT * FROM people WHERE id = ?")
        .bind(&p.id)
        .fetch_optional(&mut **tx)
        .await?
        .map(|r| person_from(&r));
    if let Some(cur) = existing {
        if cur.deleted_at.is_some() {
            // A delete or edit of a merged id applies to the person it was merged into
            // (one hop). An edit merges like a new clashing person; a different name is a
            // rename, which follows the usual clash rule.
            let Some(target) = cur.merged_into.as_deref() else {
                return Ok(Applied::IgnoredTombstoned);
            };
            let Some(live) = resolve_person(tx, target).await? else {
                return Ok(Applied::IgnoredTombstoned);
            };
            if want_deleted {
                delete_person_in(tx, &live).await?;
                return Ok(Applied::Applied);
            }
            let canon = fetch_person(tx, &live).await?;
            let mut merged = merge_fields(&canon, &p);
            let k = person_key(&p.name);
            if k != person_key(&canon.name) {
                let clash = live_person_rows(tx)
                    .await?
                    .iter()
                    .any(|o| o.id != canon.id && person_key(&o.name) == k);
                if clash {
                    touch_person(tx, &canon.id).await?;
                    return Ok(Applied::IgnoredClash);
                }
                merged.name = p.name.clone();
            }
            if same_person(&merged, &canon) {
                return Ok(Applied::Unchanged);
            }
            merged.rev = next_rev(tx).await?;
            merged.updated_at = now_ms();
            write_person(tx, &merged).await?;
            return Ok(Applied::Applied);
        }
        if want_deleted {
            delete_person_in(tx, &cur.id).await?;
            return Ok(Applied::Applied);
        }
        if same_person(&cur, &p) {
            return Ok(Applied::Unchanged);
        }
        let k = person_key(&p.name);
        let clash = live_person_rows(tx)
            .await?
            .iter()
            .any(|o| o.id != cur.id && person_key(&o.name) == k);
        if clash {
            touch_person(tx, &cur.id).await?;
            return Ok(Applied::IgnoredClash);
        }
        p.rev = next_rev(tx).await?;
        p.created_at = cur.created_at;
        p.updated_at = now_ms();
        write_person(tx, &p).await?;
        return Ok(Applied::Applied);
    }

    if want_deleted {
        insert_person_tombstone(tx, &p.id, &p.name, None).await?;
        return Ok(Applied::Applied);
    }

    let k = person_key(&p.name);
    if let Some(canon) = live_person_rows(tx)
        .await?
        .into_iter()
        .find(|o| person_key(&o.name) == k)
    {
        let mut merged = merge_fields(&canon, &p);
        if !same_person(&merged, &canon) {
            merged.rev = next_rev(tx).await?;
            merged.updated_at = now_ms();
            write_person(tx, &merged).await?;
        }
        insert_person_tombstone(tx, &p.id, &p.name, Some(&canon.id)).await?;
        return Ok(Applied::Applied);
    }

    p.rev = next_rev(tx).await?;
    p.created_at = now_ms();
    p.updated_at = p.created_at;
    write_person(tx, &p).await?;
    Ok(Applied::Applied)
}

/// The live person a pushed `person_id` refers to: the id itself, or for a merge tombstone
/// the person it was merged into (one hop; merges always target a live, never-merged row).
async fn resolve_person(tx: &mut Tx<'_>, id: &str) -> Result<Option<String>> {
    let row: Option<(Option<i64>, Option<String>)> =
        sqlx::query_as("SELECT deleted_at, merged_into FROM people WHERE id = ?")
            .bind(id)
            .fetch_optional(&mut **tx)
            .await?;
    let target = match row {
        None => return Ok(None),
        Some((None, _)) => return Ok(Some(id.to_string())),
        Some((Some(_), None)) => return Ok(None),
        Some((Some(_), Some(target))) => target,
    };
    let live: Option<i64> =
        sqlx::query_scalar("SELECT 1 FROM people WHERE id = ? AND deleted_at IS NULL")
            .bind(&target)
            .fetch_optional(&mut **tx)
            .await?;
    Ok(live.map(|_| target))
}

/// Applies one pushed gift idea. Its person (after following a merge redirect) must be
/// live, else it is ignored.
pub async fn apply_pushed_gift(tx: &mut Tx<'_>, pushed: &GiftIdea) -> Result<Applied> {
    let Some(person_id) = resolve_person(tx, &pushed.person_id).await? else {
        return Ok(Applied::IgnoredTombstoned);
    };
    let idea = pushed.idea.trim().to_string();
    let notes = blank_to_none(pushed.notes.clone());
    let want_deleted = pushed.deleted_at.is_some();
    let existing = sqlx::query("SELECT * FROM gift_ideas WHERE id = ?")
        .bind(&pushed.id)
        .fetch_optional(&mut **tx)
        .await?
        .map(|r| gift_from(&r));
    let rev;
    let now = now_ms();
    if let Some(cur) = existing {
        if cur.deleted_at.is_some() {
            return Ok(Applied::IgnoredTombstoned);
        }
        if !want_deleted
            && cur.person_id == person_id
            && cur.idea == idea
            && cur.notes == notes
            && cur.bought == pushed.bought
        {
            return Ok(Applied::Unchanged);
        }
        rev = next_rev(tx).await?;
        sqlx::query(
            "UPDATE gift_ideas SET person_id = ?, idea = ?, notes = ?, bought = ?, rev = ?,
             updated_at = ?, deleted_at = ? WHERE id = ?",
        )
        .bind(&person_id)
        .bind(&idea)
        .bind(&notes)
        .bind(pushed.bought)
        .bind(rev)
        .bind(now)
        .bind(want_deleted.then_some(now))
        .bind(&pushed.id)
        .execute(&mut **tx)
        .await?;
        return Ok(Applied::Applied);
    }
    rev = next_rev(tx).await?;
    sqlx::query(
        "INSERT INTO gift_ideas (id, person_id, idea, notes, bought, rev, created_at, updated_at, deleted_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
    )
    .bind(&pushed.id)
    .bind(&person_id)
    .bind(&idea)
    .bind(&notes)
    .bind(pushed.bought)
    .bind(rev)
    .bind(now)
    .bind(now)
    .bind(want_deleted.then_some(now))
    .execute(&mut **tx)
    .await?;
    Ok(Applied::Applied)
}

async fn insert_fact_row(tx: &mut Tx<'_>, f: &Fact, deleted: bool) -> Result<()> {
    let rev = next_rev(tx).await?;
    let now = now_ms();
    sqlx::query(
        "INSERT INTO facts (id, key, value, person_id, source, pinned, rev, created_at, updated_at,
                            deleted_at, merged_into)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
    )
    .bind(&f.id)
    .bind(&f.key)
    .bind(&f.value)
    .bind(&f.person_id)
    .bind(&f.source)
    .bind(f.pinned)
    .bind(rev)
    .bind(now)
    .bind(now)
    .bind(deleted.then_some(now))
    .bind(&f.merged_into)
    .execute(&mut **tx)
    .await?;
    Ok(())
}

async fn fetch_fact(tx: &mut Tx<'_>, id: &str) -> Result<Option<Fact>> {
    Ok(sqlx::query("SELECT * FROM facts WHERE id = ?")
        .bind(id)
        .fetch_optional(&mut **tx)
        .await?
        .map(|r| fact_from(&r)))
}

/// A new rev for a fact without changing its content.
async fn bump_fact(tx: &mut Tx<'_>, id: &str) -> Result<()> {
    let rev = next_rev(tx).await?;
    sqlx::query("UPDATE facts SET rev = ?, updated_at = ? WHERE id = ?")
        .bind(rev)
        .bind(now_ms())
        .bind(id)
        .execute(&mut **tx)
        .await?;
    Ok(())
}

/// Applies one pushed fact. Live values go through `upsert_fact`, so a changed value always
/// writes history. A person id that is unknown or tombstoned (after following a merge
/// redirect) is stored as null. A new fact whose key matches a live fact updates that fact
/// (keeping its pin) and its own id is stored as a tombstone with `merged_into` set; a later edit of that id
/// applies to the surviving fact (value, source and a non-null person; the survivor's pin
/// and a null person are kept). An edit that renames the key onto another live fact is
/// ignored and the server row is re-sent.
const SOURCE_EXTRACTED: &str = "extracted";

/// An extracted push that repeats the live value doesn't turn a fact Dan said into an
/// extracted one: it keeps the current source (so the push is Unchanged, with no new rev).
fn kept_source<'a>(pushed_source: &'a str, pushed_value: &str, cur: &'a Fact) -> &'a str {
    if pushed_source == SOURCE_EXTRACTED && pushed_value == cur.value {
        &cur.source
    } else {
        pushed_source
    }
}

pub async fn apply_pushed_fact(tx: &mut Tx<'_>, pushed: &Fact) -> Result<Applied> {
    let key = normalise_key(&pushed.key);
    if key.is_empty() {
        anyhow::bail!("fact key is empty");
    }
    let person_id = match pushed.person_id.as_deref() {
        Some(pid) => resolve_person(tx, pid).await?,
        None => None,
    };
    let want_deleted = pushed.deleted_at.is_some();
    let mut existing = fetch_fact(tx, &pushed.id).await?;
    // An edit or delete of a fact id that was merged into another fact applies to that
    // fact (one hop). Once the survivor is tombstoned, the merged id is plain ignored.
    let mut redirected = false;
    if let Some(target) = existing
        .as_ref()
        .filter(|f| f.deleted_at.is_some())
        .and_then(|f| f.merged_into.clone())
        && let Some(canon) = fetch_fact(tx, &target).await?
        && canon.deleted_at.is_none()
    {
        existing = Some(canon);
        redirected = true;
    }

    if let Some(cur) = existing {
        if cur.deleted_at.is_some() {
            return Ok(Applied::IgnoredTombstoned);
        }
        if want_deleted {
            let rev = next_rev(tx).await?;
            let now = now_ms();
            sqlx::query("UPDATE facts SET deleted_at = ?, updated_at = ?, rev = ? WHERE id = ?")
                .bind(now)
                .bind(now)
                .bind(rev)
                .bind(&cur.id)
                .execute(&mut **tx)
                .await?;
            return Ok(Applied::Applied);
        }
        let mut touched = false;
        if cur.key != key {
            let clash: Option<i64> = sqlx::query_scalar(
                "SELECT 1 FROM facts WHERE key = ? AND deleted_at IS NULL AND id != ?",
            )
            .bind(&key)
            .bind(&cur.id)
            .fetch_optional(&mut **tx)
            .await?;
            if clash.is_some() {
                bump_fact(tx, &cur.id).await?;
                return Ok(Applied::IgnoredClash);
            }
            sqlx::query("UPDATE facts SET key = ? WHERE id = ?")
                .bind(&key)
                .bind(&cur.id)
                .execute(&mut **tx)
                .await?;
            touched = true;
        }
        // upsert_fact keeps the current person on None, so clearing the link is done here.
        // A redirected edit (from a merged id) keeps the canonical's link and pin instead:
        // the phone's copy of the merged row never saw them.
        if !redirected && person_id.is_none() && cur.person_id.is_some() {
            sqlx::query("UPDATE facts SET person_id = NULL WHERE id = ?")
                .bind(&cur.id)
                .execute(&mut **tx)
                .await?;
            touched = true;
        }
        let source = kept_source(&pushed.source, &pushed.value, &cur);
        let outcome = upsert_fact(
            tx,
            &key,
            &pushed.value,
            person_id.as_deref(),
            source,
            (!redirected).then_some(pushed.pinned),
        )
        .await?;
        return Ok(match outcome {
            UpsertOutcome::Unchanged(_) if touched => {
                bump_fact(tx, &cur.id).await?;
                Applied::Applied
            }
            UpsertOutcome::Unchanged(_) => Applied::Unchanged,
            _ => Applied::Applied,
        });
    }

    let row = Fact {
        id: pushed.id.clone(),
        key: key.clone(),
        value: pushed.value.clone(),
        person_id: person_id.clone(),
        source: pushed.source.clone(),
        pinned: pushed.pinned,
        rev: 0,
        created_at: 0,
        updated_at: 0,
        deleted_at: None,
        merged_into: None,
    };
    if want_deleted {
        insert_fact_row(tx, &row, true).await?;
        return Ok(Applied::Applied);
    }
    let live = sqlx::query("SELECT * FROM facts WHERE key = ? AND deleted_at IS NULL")
        .bind(&key)
        .fetch_optional(&mut **tx)
        .await?
        .map(|r| fact_from(&r));
    if let Some(live) = live {
        if pushed.source == SOURCE_EXTRACTED && pushed.value == live.value {
            // Extraction re-found a fact that is already live (often one Alfred just saved by
            // tool before the phone synced): fold the new row in and leave the live fact alone.
            let row = Fact {
                merged_into: Some(live.id),
                ..row
            };
            insert_fact_row(tx, &row, true).await?;
            return Ok(Applied::Applied);
        }
        // The live fact keeps its pin: the phone may not have cached it (an extracted fact
        // for a key it had not seen), so its unpinned new row must not unpin it.
        let canon = match upsert_fact(
            tx,
            &key,
            &pushed.value,
            person_id.as_deref(),
            &pushed.source,
            None,
        )
        .await?
        {
            UpsertOutcome::Created(f) | UpsertOutcome::Updated(f) | UpsertOutcome::Unchanged(f) => {
                f
            }
        };
        let row = Fact {
            merged_into: Some(canon.id),
            ..row
        };
        insert_fact_row(tx, &row, true).await?;
        return Ok(Applied::Applied);
    }
    insert_fact_row(tx, &row, false).await?;
    Ok(Applied::Applied)
}

/// Applies one pushed reminder. `due_at` is re-derived from `due_local` in the server's zone
/// (the client's is ignored). A pushed `done_at` only means "done" and the server stamps its
/// own time (kept once set); a pushed `deleted_at` means cancel. A tombstone wins. A
/// `person_id` that is unknown or gone (after following a merge redirect) is stored as null.
pub async fn apply_pushed_reminder(tx: &mut Tx<'_>, tz: Tz, pushed: &Reminder) -> Result<Applied> {
    // The naive times are kept as pushed: a daily 01:30 due on the spring-forward day fires at
    // 02:30 (due_at) but stays 01:30, so the series isn't shifted an hour for good.
    parse_local(&pushed.anchor_local, tz)?;
    let (_, due_at) = parse_local(&pushed.due_local, tz)?;
    let anchor_local = parse_naive(&pushed.anchor_local)?
        .format("%Y-%m-%dT%H:%M")
        .to_string();
    let due_local = parse_naive(&pushed.due_local)?
        .format("%Y-%m-%dT%H:%M")
        .to_string();
    let text = pushed.text.trim().to_string();
    let person_id = match pushed.person_id.as_deref() {
        Some(pid) => resolve_person(tx, pid).await?,
        None => None,
    };
    let want_deleted = pushed.deleted_at.is_some();
    let want_done = pushed.done_at.is_some();
    let now = now_ms();
    let existing = sqlx::query("SELECT * FROM reminders WHERE id = ?")
        .bind(&pushed.id)
        .fetch_optional(&mut **tx)
        .await?
        .map(|r| reminder_from(&r));
    if let Some(cur) = existing {
        if cur.deleted_at.is_some() {
            return Ok(Applied::IgnoredTombstoned);
        }
        if !want_deleted
            && cur.text == text
            && cur.anchor_local == anchor_local
            && cur.due_local == due_local
            && cur.due_at == due_at
            && cur.repeat == pushed.repeat
            && cur.person_id == person_id
            && cur.snoozed_until == pushed.snoozed_until
            && cur.done_at.is_some() == want_done
        {
            return Ok(Applied::Unchanged);
        }
        let done_at = if want_done {
            cur.done_at.or(Some(now))
        } else {
            None
        };
        let rev = next_rev(tx).await?;
        sqlx::query(
            "UPDATE reminders SET text = ?, anchor_local = ?, due_local = ?, due_at = ?,
             repeat = ?, person_id = ?, snoozed_until = ?, done_at = ?, rev = ?, updated_at = ?,
             deleted_at = ? WHERE id = ?",
        )
        .bind(&text)
        .bind(&anchor_local)
        .bind(&due_local)
        .bind(due_at)
        .bind(&pushed.repeat)
        .bind(&person_id)
        .bind(pushed.snoozed_until)
        .bind(done_at)
        .bind(rev)
        .bind(now)
        .bind(want_deleted.then_some(now))
        .bind(&pushed.id)
        .execute(&mut **tx)
        .await?;
        return Ok(Applied::Applied);
    }
    let rev = next_rev(tx).await?;
    sqlx::query(
        "INSERT INTO reminders (id, text, anchor_local, due_local, due_at, repeat, person_id,
         snoozed_until, done_at, rev, created_at, updated_at, deleted_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
    )
    .bind(&pushed.id)
    .bind(&text)
    .bind(&anchor_local)
    .bind(&due_local)
    .bind(due_at)
    .bind(&pushed.repeat)
    .bind(&person_id)
    .bind(pushed.snoozed_until)
    .bind(want_done.then_some(now))
    .bind(rev)
    .bind(now)
    .bind(now)
    .bind(want_deleted.then_some(now))
    .execute(&mut **tx)
    .await?;
    Ok(Applied::Applied)
}
