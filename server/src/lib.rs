pub mod auth;
pub mod config;
pub mod db;
pub mod matching;
pub mod mcp;
pub mod store;

use std::sync::Arc;

use axum::http::StatusCode;
use axum::routing::get;
use axum::{Router, middleware};
use sqlx::SqlitePool;

pub use config::Config;
pub use db::{open_db, open_memory_db};

#[derive(Clone)]
pub struct AppState {
    pub pool: SqlitePool,
    pub token: Arc<str>,
}

pub fn app(state: AppState) -> Router {
    let protected = Router::new()
        .route("/api/sync", get(sync_placeholder))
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

async fn sync_placeholder() -> StatusCode {
    StatusCode::NOT_IMPLEMENTED
}
