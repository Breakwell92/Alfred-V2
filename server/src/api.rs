//! REST sync API for the app's lists screen.

use axum::Json;
use axum::extract::{Query, State};
use axum::http::StatusCode;
use axum::response::{IntoResponse, Response};
use serde::{Deserialize, Serialize};

use crate::AppState;
use crate::facts::{Fact, normalise_key};
use crate::people::{GiftIdea, Person, parse_birthday};
use crate::reminders::{REPEATS, Reminder};
use crate::store::{self, Item, List};
use crate::sync;
use crate::time::parse_local;

#[derive(Serialize, Deserialize, Debug)]
pub struct SyncResponse {
    pub rev: i64,
    pub lists: Vec<List>,
    pub items: Vec<Item>,
    pub people: Vec<Person>,
    pub gift_ideas: Vec<GiftIdea>,
    pub facts: Vec<Fact>,
    pub reminders: Vec<Reminder>,
}

/// An item as pushed by the phone. `rev`, `created_at` and `updated_at` are
/// accepted but ignored, and optional so the phone can send rows it never got a rev for.
#[derive(Deserialize, Debug)]
pub struct PushedItem {
    pub id: String,
    pub list_id: String,
    pub text: String,
    pub done: bool,
    #[serde(default)]
    pub due_date: Option<String>,
    #[serde(default)]
    pub notes: Option<String>,
    pub position: f64,
    #[serde(default)]
    pub deleted_at: Option<i64>,
    #[serde(default)]
    #[allow(dead_code)]
    pub rev: Option<i64>,
    #[serde(default)]
    #[allow(dead_code)]
    pub created_at: Option<i64>,
    #[serde(default)]
    #[allow(dead_code)]
    pub updated_at: Option<i64>,
}

/// A person as pushed by the phone; client `rev`/`created_at`/`updated_at` are ignored.
#[derive(Deserialize, Debug)]
pub struct PushedPerson {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub nicknames: Vec<String>,
    #[serde(default)]
    pub relationship: Option<String>,
    #[serde(default)]
    pub birthday_month: Option<i64>,
    #[serde(default)]
    pub birthday_day: Option<i64>,
    #[serde(default)]
    pub birthday_year: Option<i64>,
    #[serde(default)]
    pub notes: Option<String>,
    #[serde(default)]
    pub deleted_at: Option<i64>,
    #[serde(default)]
    #[allow(dead_code)]
    pub rev: Option<i64>,
    #[serde(default)]
    #[allow(dead_code)]
    pub created_at: Option<i64>,
    #[serde(default)]
    #[allow(dead_code)]
    pub updated_at: Option<i64>,
}

/// A gift idea as pushed by the phone; client `rev`/`created_at`/`updated_at` are ignored.
#[derive(Deserialize, Debug)]
pub struct PushedGiftIdea {
    pub id: String,
    pub person_id: String,
    pub idea: String,
    #[serde(default)]
    pub notes: Option<String>,
    #[serde(default)]
    pub bought: bool,
    #[serde(default)]
    pub deleted_at: Option<i64>,
    #[serde(default)]
    #[allow(dead_code)]
    pub rev: Option<i64>,
    #[serde(default)]
    #[allow(dead_code)]
    pub created_at: Option<i64>,
    #[serde(default)]
    #[allow(dead_code)]
    pub updated_at: Option<i64>,
}

/// A reminder as pushed by the phone; `due_at` and the client `rev`/`created_at`/`updated_at`
/// are ignored (the server re-derives `due_at` from `due_local`).
#[derive(Deserialize, Debug)]
pub struct PushedReminder {
    pub id: String,
    pub text: String,
    pub anchor_local: String,
    pub due_local: String,
    #[serde(default)]
    #[allow(dead_code)]
    pub due_at: Option<i64>,
    pub repeat: String,
    #[serde(default)]
    pub person_id: Option<String>,
    #[serde(default)]
    pub snoozed_until: Option<i64>,
    #[serde(default)]
    pub done_at: Option<i64>,
    #[serde(default)]
    pub deleted_at: Option<i64>,
    #[serde(default)]
    #[allow(dead_code)]
    pub rev: Option<i64>,
    #[serde(default)]
    #[allow(dead_code)]
    pub created_at: Option<i64>,
    #[serde(default)]
    #[allow(dead_code)]
    pub updated_at: Option<i64>,
}

fn said() -> String {
    "said".to_string()
}

/// A fact as pushed by the phone; client `rev`/`created_at`/`updated_at` are ignored.
#[derive(Deserialize, Debug)]
pub struct PushedFact {
    pub id: String,
    pub key: String,
    pub value: String,
    #[serde(default)]
    pub person_id: Option<String>,
    /// "said" (default) or "extracted".
    #[serde(default = "said")]
    pub source: String,
    #[serde(default)]
    pub pinned: bool,
    #[serde(default)]
    pub deleted_at: Option<i64>,
    #[serde(default)]
    #[allow(dead_code)]
    pub rev: Option<i64>,
    #[serde(default)]
    #[allow(dead_code)]
    pub created_at: Option<i64>,
    #[serde(default)]
    #[allow(dead_code)]
    pub updated_at: Option<i64>,
}

/// A missing or `null` collection is empty.
fn null_as_empty<'de, D, T>(d: D) -> Result<Vec<T>, D::Error>
where
    D: serde::Deserializer<'de>,
    T: Deserialize<'de>,
{
    Ok(Option::<Vec<T>>::deserialize(d)?.unwrap_or_default())
}

/// Every collection is optional (missing or null), so M2 clients that push only `items`
/// keep working.
#[derive(Deserialize, Debug)]
pub struct PushRequest {
    pub since: i64,
    #[serde(default, deserialize_with = "null_as_empty")]
    pub items: Vec<PushedItem>,
    #[serde(default, deserialize_with = "null_as_empty")]
    pub people: Vec<PushedPerson>,
    #[serde(default, deserialize_with = "null_as_empty")]
    pub gift_ideas: Vec<PushedGiftIdea>,
    #[serde(default, deserialize_with = "null_as_empty")]
    pub facts: Vec<PushedFact>,
    #[serde(default, deserialize_with = "null_as_empty")]
    pub reminders: Vec<PushedReminder>,
}

#[derive(Deserialize)]
pub struct SinceQuery {
    #[serde(default)]
    since: i64,
}

pub enum ApiError {
    BadRequest(String),
    Internal(anyhow::Error),
}

impl From<anyhow::Error> for ApiError {
    fn from(e: anyhow::Error) -> Self {
        ApiError::Internal(e)
    }
}

impl From<sqlx::Error> for ApiError {
    fn from(e: sqlx::Error) -> Self {
        ApiError::Internal(e.into())
    }
}

impl IntoResponse for ApiError {
    fn into_response(self) -> Response {
        match self {
            ApiError::BadRequest(m) => (StatusCode::BAD_REQUEST, m).into_response(),
            ApiError::Internal(e) => {
                tracing::error!("sync error: {e:#}");
                StatusCode::INTERNAL_SERVER_ERROR.into_response()
            }
        }
    }
}

async fn changes(pool: &sqlx::SqlitePool, since: i64) -> Result<Json<SyncResponse>, ApiError> {
    let c = sync::changes_since(pool, since).await?;
    Ok(Json(SyncResponse {
        rev: c.rev,
        lists: c.lists,
        items: c.items,
        people: c.people,
        gift_ideas: c.gift_ideas,
        facts: c.facts,
        reminders: c.reminders,
    }))
}

pub async fn get_sync(
    State(state): State<AppState>,
    Query(q): Query<SinceQuery>,
) -> Result<Json<SyncResponse>, ApiError> {
    changes(&state.pool, q.since).await
}

fn check_id(kind: &str, id: &str) -> Result<(), ApiError> {
    if uuid::Uuid::parse_str(id).is_err() {
        return Err(ApiError::BadRequest(format!("invalid {kind} id {id}")));
    }
    Ok(())
}

fn validate(p: &PushedItem) -> Result<(), ApiError> {
    check_id("item", &p.id)?;
    if p.deleted_at.is_none() && p.text.trim().is_empty() {
        return Err(ApiError::BadRequest("item text must not be blank".into()));
    }
    if let Some(d) = &p.due_date
        && chrono::NaiveDate::parse_from_str(d, "%Y-%m-%d").is_err()
    {
        return Err(ApiError::BadRequest(format!("invalid due_date {d}")));
    }
    if !p.position.is_finite() {
        return Err(ApiError::BadRequest("invalid position".into()));
    }
    Ok(())
}

fn validate_person(p: &PushedPerson) -> Result<(), ApiError> {
    check_id("person", &p.id)?;
    if p.deleted_at.is_some() {
        return Ok(());
    }
    if p.name.trim().is_empty() {
        return Err(ApiError::BadRequest("person name must not be blank".into()));
    }
    let birthday = match (p.birthday_year, p.birthday_month, p.birthday_day) {
        (None, None, None) => None,
        (None, Some(m), Some(d)) => Some(format!("{m:02}-{d:02}")),
        (Some(y), Some(m), Some(d)) => Some(format!("{y:04}-{m:02}-{d:02}")),
        _ => {
            return Err(ApiError::BadRequest(
                "birthday needs both month and day".into(),
            ));
        }
    };
    if let Some(b) = birthday
        && parse_birthday(&b).is_err()
    {
        return Err(ApiError::BadRequest(format!("invalid birthday {b}")));
    }
    Ok(())
}

fn validate_gift(g: &PushedGiftIdea) -> Result<(), ApiError> {
    check_id("gift idea", &g.id)?;
    if g.deleted_at.is_none() && g.idea.trim().is_empty() {
        return Err(ApiError::BadRequest("gift idea must not be blank".into()));
    }
    Ok(())
}

fn validate_fact(f: &PushedFact) -> Result<(), ApiError> {
    check_id("fact", &f.id)?;
    if normalise_key(&f.key).is_empty() {
        return Err(ApiError::BadRequest(format!("invalid fact key {}", f.key)));
    }
    if f.deleted_at.is_none() && f.value.trim().is_empty() {
        return Err(ApiError::BadRequest("fact value must not be blank".into()));
    }
    if f.source != "said" && f.source != "extracted" {
        return Err(ApiError::BadRequest(format!(
            "fact source must be said or extracted, not {}",
            f.source
        )));
    }
    Ok(())
}

fn validate_reminder(r: &PushedReminder, tz: chrono_tz::Tz) -> Result<(), ApiError> {
    check_id("reminder", &r.id)?;
    if r.deleted_at.is_none() && r.text.trim().is_empty() {
        return Err(ApiError::BadRequest(
            "reminder text must not be blank".into(),
        ));
    }
    if !REPEATS.contains(&r.repeat.as_str()) {
        return Err(ApiError::BadRequest(format!("invalid repeat {}", r.repeat)));
    }
    for (name, v) in [
        ("due_local", &r.due_local),
        ("anchor_local", &r.anchor_local),
    ] {
        if parse_local(v, tz).is_err() {
            return Err(ApiError::BadRequest(format!("invalid {name} {v}")));
        }
    }
    Ok(())
}

pub async fn post_sync(
    State(state): State<AppState>,
    Json(req): Json<PushRequest>,
) -> Result<Json<SyncResponse>, ApiError> {
    for p in &req.items {
        validate(p)?;
    }
    for p in &req.people {
        validate_person(p)?;
    }
    for g in &req.gift_ideas {
        validate_gift(g)?;
    }
    for f in &req.facts {
        validate_fact(f)?;
    }
    for r in &req.reminders {
        validate_reminder(r, state.tz)?;
    }
    let mut tx = state.pool.begin_with("BEGIN IMMEDIATE").await?;
    // People first, so gift ideas and facts in the same push can refer to them.
    for p in req.people {
        let person = Person {
            id: p.id,
            name: p.name,
            nicknames: p.nicknames,
            relationship: p.relationship,
            birthday_month: p.birthday_month,
            birthday_day: p.birthday_day,
            birthday_year: p.birthday_year,
            notes: p.notes,
            rev: 0,
            created_at: 0,
            updated_at: 0,
            deleted_at: p.deleted_at,
            merged_into: None,
        };
        sync::apply_pushed_person(&mut tx, &person).await?;
    }
    for g in req.gift_ideas {
        let gift = GiftIdea {
            id: g.id,
            person_id: g.person_id,
            idea: g.idea,
            notes: g.notes,
            bought: g.bought,
            rev: 0,
            created_at: 0,
            updated_at: 0,
            deleted_at: g.deleted_at,
        };
        sync::apply_pushed_gift(&mut tx, &gift).await?;
    }
    for f in req.facts {
        let fact = Fact {
            id: f.id,
            key: f.key,
            value: f.value,
            person_id: f.person_id,
            source: f.source,
            pinned: f.pinned,
            rev: 0,
            created_at: 0,
            updated_at: 0,
            deleted_at: f.deleted_at,
            merged_into: None,
        };
        sync::apply_pushed_fact(&mut tx, &fact).await?;
    }
    for r in req.reminders {
        let reminder = Reminder {
            id: r.id,
            text: r.text,
            anchor_local: r.anchor_local,
            due_local: r.due_local,
            due_at: 0,
            repeat: r.repeat,
            person_id: r.person_id,
            snoozed_until: r.snoozed_until,
            done_at: r.done_at,
            rev: 0,
            created_at: 0,
            updated_at: 0,
            deleted_at: r.deleted_at,
        };
        sync::apply_pushed_reminder(&mut tx, state.tz, &reminder).await?;
    }
    for p in req.items {
        let item = Item {
            id: p.id,
            list_id: p.list_id,
            text: p.text,
            done: p.done,
            due_date: p.due_date,
            notes: p.notes,
            position: p.position,
            rev: 0,
            created_at: 0,
            updated_at: 0,
            deleted_at: p.deleted_at,
        };
        store::apply_pushed_item(&mut tx, &item).await?;
    }
    tx.commit().await?;
    changes(&state.pool, req.since).await
}
