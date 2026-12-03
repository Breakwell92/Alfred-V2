use std::sync::Arc;

use alfred_server::{AppState, Config, app, open_db};
use tracing_subscriber::EnvFilter;

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    let _ = dotenvy::dotenv();
    tracing_subscriber::fmt()
        .with_env_filter(
            EnvFilter::try_from_default_env().unwrap_or_else(|_| EnvFilter::new("info")),
        )
        .init();
    let config = Config::from_env()?;
    let pool = open_db(&config.database).await?;
    if std::env::args().nth(1).as_deref() == Some("google-login") {
        return alfred_server::google::login(&config, &pool).await;
    }
    let state = AppState {
        pool,
        token: Arc::from(config.token.as_str()),
        tz: config.tz,
    };
    let listener = tokio::net::TcpListener::bind(config.bind).await?;
    tracing::info!("alfred-server listening on {}", listener.local_addr()?);
    axum::serve(listener, app(state)).await?;
    Ok(())
}
