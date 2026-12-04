use std::sync::Arc;

use alfred_server::gmail::{GmailApi, HttpGmail};
use alfred_server::google::TokenSource;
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
    // Built whenever a Google client is configured: the signed-in account is looked up on
    // each call, so running google-login later takes effect without a restart.
    let gmail = config.google.clone().map(|client| {
        Arc::new(HttpGmail::new(TokenSource::new(pool.clone(), client))) as Arc<dyn GmailApi>
    });
    if gmail.is_none() {
        tracing::info!("Gmail is off: GOOGLE_CLIENT_ID and GOOGLE_CLIENT_SECRET are not set");
    }
    let state = AppState {
        pool,
        token: Arc::from(config.token.as_str()),
        tz: config.tz,
        gmail,
    };
    let listener = tokio::net::TcpListener::bind(config.bind).await?;
    tracing::info!("alfred-server listening on {}", listener.local_addr()?);
    axum::serve(listener, app(state)).await?;
    Ok(())
}
