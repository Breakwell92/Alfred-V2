//! Reminders. Same conventions as `store` and `people`: every write takes the next global
//! `rev` inside a `BEGIN IMMEDIATE` transaction, deletes are tombstones, times are epoch ms.
//! `due_local` is the source of truth; `due_at` is derived from it in the configured zone.

use anyhow::{Result, anyhow};
use chrono_tz::Tz;
use serde::{Deserialize, Serialize};
use sqlx::{Row, SqlitePool, sqlite::SqliteRow};

use crate::store::{new_id, next_rev, now_ms};
use crate::time::parse_local;

pub const REPEATS: [&str; 5] = ["none", "daily", "weekly", "monthly", "yearly"];

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Reminder {
    pub id: String,
    pub text: String,
    pub anchor_local: String,
    pub due_local: String,
    pub due_at: i64,
    pub repeat: String,
    pub person_id: Option<String>,
    pub snoozed_until: Option<i64>,
    pub done_at: Option<i64>,
    pub rev: i64,
    pub created_at: i64,
    pub updated_at: i64,
    pub deleted_at: Option<i64>,
}

#[derive(Debug)]
pub struct NewReminder {
    pub text: String,
    /// Local ISO date-time, `YYYY-MM-DDTHH:MM`.
    pub when_local: String,
    pub repeat: String,
    pub person_id: Option<String>,
}

pub(crate) fn reminder_from(r: &SqliteRow) -> Reminder {
    Reminder {
        id: r.get("id"),
        text: r.get("text"),
        anchor_local: r.get("anchor_local"),
        due_local: r.get("due_local"),
        due_at: r.get("due_at"),
        repeat: r.get("repeat"),
        person_id: r.get("person_id"),
        snoozed_until: r.get("snoozed_until"),
        done_at: r.get("done_at"),
        rev: r.get("rev"),
        created_at: r.get("created_at"),
        updated_at: r.get("updated_at"),
        deleted_at: r.get("deleted_at"),
    }
}

/// When the reminder next fires. A snooze wins for a one-off reminder (even past its due
/// time); for a repeating one the earlier of `snoozed_until` and `due_at`, so a long snooze
/// never skips the next occurrence. No snooze: `due_at`.
pub fn fire_at(r: &Reminder) -> i64 {
    match r.snoozed_until {
        Some(s) if r.repeat == "none" => s,
        Some(s) => s.min(r.due_at),
        None => r.due_at,
    }
}

pub async fn add_reminder(
    pool: &SqlitePool,
    tz: Tz,
    new: NewReminder,
    now_ms_: i64,
) -> Result<Reminder> {
    let text = new.text.trim();
    if text.is_empty() {
        return Err(anyhow!("Reminder text must not be empty."));
    }
    if !REPEATS.contains(&new.repeat.as_str()) {
        return Err(anyhow!(
            "Repeat must be one of none, daily, weekly, monthly or yearly."
        ));
    }
    let (naive, due_at) = parse_local(&new.when_local, tz)?;
    if due_at <= now_ms_ {
        return Err(anyhow!("That time has already passed."));
    }
    let local = naive.format("%Y-%m-%dT%H:%M").to_string();
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await?;
    if let Some(pid) = &new.person_id {
        let live: Option<i64> =
            sqlx::query_scalar("SELECT 1 FROM people WHERE id = ? AND deleted_at IS NULL")
                .bind(pid)
                .fetch_optional(&mut *tx)
                .await?;
        if live.is_none() {
            return Err(anyhow!("unknown person {pid}"));
        }
    }
    let rev = next_rev(&mut tx).await?;
    let now = now_ms();
    let r = Reminder {
        id: new_id(),
        text: text.to_string(),
        anchor_local: local.clone(),
        due_local: local,
        due_at,
        repeat: new.repeat,
        person_id: new.person_id,
        snoozed_until: None,
        done_at: None,
        rev,
        created_at: now,
        updated_at: now,
        deleted_at: None,
    };
    sqlx::query(
        "INSERT INTO reminders (id, text, anchor_local, due_local, due_at, repeat, person_id,
         snoozed_until, done_at, rev, created_at, updated_at, deleted_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, NULL, NULL, ?, ?, ?, NULL)",
    )
    .bind(&r.id)
    .bind(&r.text)
    .bind(&r.anchor_local)
    .bind(&r.due_local)
    .bind(r.due_at)
    .bind(&r.repeat)
    .bind(&r.person_id)
    .bind(r.rev)
    .bind(r.created_at)
    .bind(r.updated_at)
    .execute(&mut *tx)
    .await?;
    tx.commit().await?;
    Ok(r)
}

/// Any reminder by id, tombstones included.
pub async fn get_reminder(pool: &SqlitePool, id: &str) -> Result<Option<Reminder>> {
    Ok(sqlx::query("SELECT * FROM reminders WHERE id = ?")
        .bind(id)
        .fetch_optional(pool)
        .await?
        .map(|r| reminder_from(&r)))
}

/// Reminders that are not deleted and not done, ordered by fire time.
pub async fn live_reminders(pool: &SqlitePool) -> Result<Vec<Reminder>> {
    let rows = sqlx::query(
        "SELECT * FROM reminders WHERE deleted_at IS NULL AND done_at IS NULL
         ORDER BY CASE WHEN repeat = 'none' THEN COALESCE(snoozed_until, due_at)
                      ELSE MIN(COALESCE(snoozed_until, due_at), due_at) END,
                  created_at, id",
    )
    .fetch_all(pool)
    .await?;
    Ok(rows.iter().map(reminder_from).collect())
}

pub async fn snooze(pool: &SqlitePool, id: &str, until_ms: i64) -> Result<Reminder> {
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await?;
    let live: Option<i64> =
        sqlx::query_scalar("SELECT 1 FROM reminders WHERE id = ? AND deleted_at IS NULL")
            .bind(id)
            .fetch_optional(&mut *tx)
            .await?;
    if live.is_none() {
        return Err(anyhow!("unknown reminder {id}"));
    }
    let rev = next_rev(&mut tx).await?;
    sqlx::query("UPDATE reminders SET snoozed_until = ?, rev = ?, updated_at = ? WHERE id = ?")
        .bind(until_ms)
        .bind(rev)
        .bind(now_ms())
        .bind(id)
        .execute(&mut *tx)
        .await?;
    let row = sqlx::query("SELECT * FROM reminders WHERE id = ?")
        .bind(id)
        .fetch_one(&mut *tx)
        .await?;
    tx.commit().await?;
    Ok(reminder_from(&row))
}

/// Tombstones the reminder (for a repeating one, the whole series).
pub async fn cancel(pool: &SqlitePool, id: &str) -> Result<()> {
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await?;
    let live: Option<i64> =
        sqlx::query_scalar("SELECT 1 FROM reminders WHERE id = ? AND deleted_at IS NULL")
            .bind(id)
            .fetch_optional(&mut *tx)
            .await?;
    if live.is_none() {
        return Err(anyhow!("unknown reminder {id}"));
    }
    let rev = next_rev(&mut tx).await?;
    let now = now_ms();
    sqlx::query("UPDATE reminders SET deleted_at = ?, updated_at = ?, rev = ? WHERE id = ?")
        .bind(now)
        .bind(now)
        .bind(rev)
        .bind(id)
        .execute(&mut *tx)
        .await?;
    tx.commit().await?;
    Ok(())
}
