pub mod api;
pub mod auth;
pub mod config;
pub mod db;
pub mod facts;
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
}

pub fn app(state: AppState) -> Router {
    let protected = Router::new()
        .route("/api/sync", get(api::get_sync).post(api::post_sync))
        .nest_service("/mcp", mcp::service(state.pool.clone()))
        .layer(middleware::from_fn_with_state(
            state.clone(),
            auth::require_token,
        ));
    Router::new()
        .route("/health", get(|| async { "ok" }))
        .merge(protected)
        .with_state(state)
}
