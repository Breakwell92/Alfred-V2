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
}

// Hand-written so the token can never reach logs through `{:?}`.
impl std::fmt::Debug for Config {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Config")
            .field("bind", &self.bind)
            .field("token", &"<redacted>")
            .field("database", &self.database)
            .field("tz", &self.tz)
            .finish()
    }
}

impl Config {
    pub fn from_env() -> anyhow::Result<Config> {
        Config::from_parts(
            std::env::var("ALFRED_BIND").ok().as_deref(),
            std::env::var("ALFRED_TOKEN").ok().as_deref(),
            std::env::var("ALFRED_DATABASE").ok().as_deref(),
            std::env::var("ALFRED_TZ").ok().as_deref(),
        )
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
        })
    }
}
