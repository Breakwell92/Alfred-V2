//! REST sync API for the app's lists screen.

use axum::Json;
use axum::extract::{Query, State};
use axum::http::StatusCode;
use axum::response::{IntoResponse, Response};
use serde::{Deserialize, Serialize};

use crate::AppState;
use crate::store::{self, Item, List};

#[derive(Serialize, Deserialize, Debug)]
pub struct SyncResponse {
    pub rev: i64,
    pub lists: Vec<List>,
    pub items: Vec<Item>,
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

#[derive(Deserialize, Debug)]
pub struct PushRequest {
    pub since: i64,
    pub items: Vec<PushedItem>,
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
    let (rev, lists, items) = store::changes_since(pool, since).await?;
    Ok(Json(SyncResponse { rev, lists, items }))
}

pub async fn get_sync(
    State(state): State<AppState>,
    Query(q): Query<SinceQuery>,
) -> Result<Json<SyncResponse>, ApiError> {
    changes(&state.pool, q.since).await
}

fn validate(p: &PushedItem) -> Result<(), ApiError> {
    if uuid::Uuid::parse_str(&p.id).is_err() {
        return Err(ApiError::BadRequest(format!("invalid item id {}", p.id)));
    }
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

pub async fn post_sync(
    State(state): State<AppState>,
    Json(req): Json<PushRequest>,
) -> Result<Json<SyncResponse>, ApiError> {
    for p in &req.items {
        validate(p)?;
    }
    let mut tx = state.pool.begin_with("BEGIN IMMEDIATE").await?;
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
