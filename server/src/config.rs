use std::net::SocketAddr;
use std::path::PathBuf;

use anyhow::{Context, bail};

pub const MIN_TOKEN_LEN: usize = 32;

#[derive(Clone)]
pub struct Config {
    pub bind: SocketAddr,
    pub token: String,
    pub database: PathBuf,
    pub tz: chrono_tz::Tz,
    /// Google OAuth Desktop-app client for Gmail; `None` when not configured.
    pub google: Option<GoogleClient>,
}

#[derive(Clone)]
pub struct GoogleClient {
    pub client_id: String,
    pub client_secret: String,
}

// Hand-written so the client secret can never reach logs through `{:?}`.
impl std::fmt::Debug for GoogleClient {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("GoogleClient")
            .field("client_id", &self.client_id)
            .field("client_secret", &"<redacted>")
            .finish()
    }
}

impl GoogleClient {
    /// Both values must be present and non-blank, otherwise Gmail stays off.
    pub fn from_parts(
        client_id: Option<&str>,
        client_secret: Option<&str>,
    ) -> Option<GoogleClient> {
        let client_id = client_id.map(str::trim).filter(|s| !s.is_empty())?;
        let client_secret = client_secret.map(str::trim).filter(|s| !s.is_empty())?;
        Some(GoogleClient {
            client_id: client_id.to_string(),
            client_secret: client_secret.to_string(),
        })
    }
}

// Hand-written so the token can never reach logs through `{:?}`.
impl std::fmt::Debug for Config {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Config")
            .field("bind", &self.bind)
            .field("token", &"<redacted>")
            .field("database", &self.database)
            .field("tz", &self.tz)
            .field("google", &self.google)
            .finish()
    }
}

impl Config {
    pub fn from_env() -> anyhow::Result<Config> {
        let mut config = Config::from_parts(
            std::env::var("ALFRED_BIND").ok().as_deref(),
            std::env::var("ALFRED_TOKEN").ok().as_deref(),
            std::env::var("ALFRED_DATABASE").ok().as_deref(),
            std::env::var("ALFRED_TZ").ok().as_deref(),
        )?;
        config.google = GoogleClient::from_parts(
            std::env::var("GOOGLE_CLIENT_ID").ok().as_deref(),
            std::env::var("GOOGLE_CLIENT_SECRET").ok().as_deref(),
        );
        Ok(config)
    }

    pub fn from_parts(
        bind: Option<&str>,
        token: Option<&str>,
        database: Option<&str>,
        tz: Option<&str>,
    ) -> anyhow::Result<Config> {
        let bind: SocketAddr = bind
            .unwrap_or("127.0.0.1:8787")
            .parse()
            .context("ALFRED_BIND is not a valid socket address")?;
        if !bind.ip().is_loopback() {
            bail!("ALFRED_BIND must be a loopback address; Tailscale serve is the front door");
        }
        let Some(token) = token else {
            bail!("ALFRED_TOKEN is not set");
        };
        if token.chars().count() < MIN_TOKEN_LEN {
            bail!("ALFRED_TOKEN must be at least {MIN_TOKEN_LEN} characters");
        }
        if token.starts_with("replace-me") {
            bail!(
                "ALFRED_TOKEN is still the placeholder; generate one with `openssl rand -hex 32`"
            );
        }
        let tz: chrono_tz::Tz = tz
            .unwrap_or("Europe/London")
            .parse()
            .map_err(|e| anyhow::anyhow!("ALFRED_TZ is not a valid time zone: {e}"))?;
        Ok(Config {
            bind,
            token: token.to_string(),
            database: PathBuf::from(database.unwrap_or("data/alfred.db")),
            tz,
            google: None,
        })
    }
}
