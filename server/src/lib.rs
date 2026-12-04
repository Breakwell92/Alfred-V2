pub mod api;
pub mod auth;
pub mod birthdays;
pub mod config;
pub mod db;
pub mod facts;
pub mod gmail;
pub mod google;
pub mod matching;
pub mod mcp;
pub mod people;
pub mod reminders;
pub mod store;
pub mod sync;
pub mod time;

use std::sync::Arc;

use axum::routing::get;
use axum::{Router, middleware};
use sqlx::SqlitePool;

pub use config::Config;
pub use db::{open_db, open_memory_db};

#[derive(Clone)]
pub struct AppState {
    pub pool: SqlitePool,
    pub token: Arc<str>,
    pub tz: chrono_tz::Tz,
    /// Gmail, when a Google client is configured; the tools say so when it isn't.
    pub gmail: Option<Arc<dyn gmail::GmailApi>>,
}

/// Source of "now" in epoch ms for the MCP tools; tests pin it.
pub type Clock = Arc<dyn Fn() -> i64 + Send + Sync>;

pub fn app(state: AppState) -> Router {
    app_with_clock(state, Arc::new(store::now_ms))
}

pub fn app_with_clock(state: AppState, clock: Clock) -> Router {
    let protected = Router::new()
        .route("/api/sync", get(api::get_sync).post(api::post_sync))
        .nest_service(
            "/mcp",
            mcp::service(state.pool.clone(), state.tz, clock, state.gmail.clone()),
        )
        .layer(middleware::from_fn_with_state(
            state.clone(),
            auth::require_token,
        ));
    Router::new()
        .route("/health", get(|| async { "ok" }))
        .merge(protected)
        .with_state(state)
}
