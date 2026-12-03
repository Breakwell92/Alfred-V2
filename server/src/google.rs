//! Google sign-in (one-off, Desktop-app OAuth with PKCE and a loopback redirect)
//! and access-token refresh for the Gmail tools.
//!
//! Tokens, auth codes and the client secret are never logged, printed or Debug-formatted.

use std::sync::{Arc, Mutex};
use std::time::Duration;

use anyhow::{Context, anyhow, bail};
use axum::Router;
use axum::extract::{Query, State};
use axum::http::StatusCode;
use axum::response::Html;
use axum::routing::get;
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use serde::Deserialize;
use sha2::{Digest, Sha256};
use sqlx::SqlitePool;
use subtle::ConstantTimeEq;
use tokio::sync::oneshot;

use crate::Clock;
use crate::config::{Config, GoogleClient};

pub const SCOPE_READONLY: &str = "https://www.googleapis.com/auth/gmail.readonly";
pub const SCOPE_SEND: &str = "https://www.googleapis.com/auth/gmail.send";
pub const AUTH_URL: &str = "https://accounts.google.com/o/oauth2/v2/auth";
pub const TOKEN_URL: &str = "https://oauth2.googleapis.com/token";
pub const GMAIL_BASE: &str = "https://gmail.googleapis.com";

/// Refresh this long before Google says the access token expires.
const EXPIRY_MARGIN_MS: i64 = 60_000;
const HTTP_TIMEOUT: Duration = Duration::from_secs(30);
const LOGIN_WAIT: Duration = Duration::from_secs(5 * 60);

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum GmailError {
    NotConnected,
    /// A failed call to Google. Never carries tokens or message bodies.
    Http(String),
    NotFound,
}

impl std::fmt::Display for GmailError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            GmailError::NotConnected => {
                f.write_str("Gmail isn't connected. Run google-login on the Mac.")
            }
            GmailError::Http(msg) => write!(f, "Gmail request failed: {msg}"),
            GmailError::NotFound => f.write_str("That email wasn't found."),
        }
    }
}

impl std::error::Error for GmailError {}

/// Stores the signed-in account, replacing any earlier one (there is only ever one row).
pub async fn save_account(
    pool: &SqlitePool,
    email: &str,
    refresh_token: &str,
    now_ms: i64,
) -> sqlx::Result<()> {
    sqlx::query(
        "INSERT INTO google_account (id, email, refresh_token, updated_at) VALUES (1, ?, ?, ?)
         ON CONFLICT (id) DO UPDATE SET
           email = excluded.email,
           refresh_token = excluded.refresh_token,
           updated_at = excluded.updated_at",
    )
    .bind(email)
    .bind(refresh_token)
    .bind(now_ms)
    .execute(pool)
    .await?;
    Ok(())
}

/// The signed-in account as `(email, refresh_token)`, if any.
pub async fn load_account(pool: &SqlitePool) -> sqlx::Result<Option<(String, String)>> {
    sqlx::query_as("SELECT email, refresh_token FROM google_account WHERE id = 1")
        .fetch_optional(pool)
        .await
}

pub fn auth_url(client_id: &str, redirect_uri: &str, challenge: &str, state: &str) -> String {
    auth_url_at(AUTH_URL, client_id, redirect_uri, challenge, state)
}

fn auth_url_at(
    base: &str,
    client_id: &str,
    redirect_uri: &str,
    challenge: &str,
    state: &str,
) -> String {
    let scope = format!("{SCOPE_READONLY} {SCOPE_SEND}");
    url::Url::parse_with_params(
        base,
        [
            ("client_id", client_id),
            ("redirect_uri", redirect_uri),
            ("response_type", "code"),
            ("scope", scope.as_str()),
            ("access_type", "offline"),
            ("prompt", "consent"),
            ("code_challenge", challenge),
            ("code_challenge_method", "S256"),
            ("state", state),
        ],
    )
    .expect("auth endpoint is a valid URL")
    .to_string()
}

fn random_token() -> String {
    let mut bytes = [0u8; 32];
    rand::fill(&mut bytes);
    URL_SAFE_NO_PAD.encode(bytes)
}

/// A PKCE `(verifier, challenge)`: 43-char random verifier, S256 challenge.
pub fn pkce_pair() -> (String, String) {
    let verifier = random_token();
    let challenge = URL_SAFE_NO_PAD.encode(Sha256::digest(verifier.as_bytes()));
    (verifier, challenge)
}

fn http_client() -> reqwest::Client {
    reqwest::Client::builder()
        .timeout(HTTP_TIMEOUT)
        .build()
        .expect("building HTTP client")
}

#[derive(Deserialize)]
struct TokenReply {
    access_token: String,
    expires_in: i64,
    refresh_token: Option<String>,
}

#[derive(Deserialize)]
struct OAuthErrorReply {
    error: String,
}

enum TokenFailure {
    InvalidGrant,
    Other(String),
}

/// Posts a form to the token endpoint. Failures carry only the status and OAuth error code.
async fn post_token(
    http: &reqwest::Client,
    url: &str,
    form: &[(&str, &str)],
) -> Result<TokenReply, TokenFailure> {
    let res = http.post(url).form(form).send().await.map_err(|e| {
        TokenFailure::Other(format!("token endpoint unreachable: {}", e.without_url()))
    })?;
    let status = res.status();
    if status.is_success() {
        return res
            .json::<TokenReply>()
            .await
            .map_err(|_| TokenFailure::Other("token endpoint sent an unexpected reply".into()));
    }
    let code = res
        .json::<OAuthErrorReply>()
        .await
        .map(|e| e.error)
        .unwrap_or_default();
    if code == "invalid_grant" {
        Err(TokenFailure::InvalidGrant)
    } else {
        Err(TokenFailure::Other(
            format!("token endpoint {status} {code}")
                .trim_end()
                .to_string(),
        ))
    }
}

struct CachedToken {
    access_token: String,
    expires_at_ms: i64,
}

struct TokenSourceInner {
    pool: SqlitePool,
    client: GoogleClient,
    token_url: String,
    clock: Clock,
    http: reqwest::Client,
    cache: tokio::sync::Mutex<Option<CachedToken>>,
}

/// Hands out Gmail access tokens, refreshing from the stored refresh token as needed.
/// Cheap to clone; clones share one cache.
#[derive(Clone)]
pub struct TokenSource {
    inner: Arc<TokenSourceInner>,
}

impl std::fmt::Debug for TokenSource {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("TokenSource")
            .field("token_url", &self.inner.token_url)
            .finish_non_exhaustive()
    }
}

impl TokenSource {
    pub fn new(pool: SqlitePool, client: GoogleClient) -> Self {
        Self::with_endpoint(
            pool,
            client,
            TOKEN_URL.to_string(),
            Arc::new(crate::store::now_ms),
        )
    }

    /// For tests: a stub token endpoint and a pinned clock.
    pub fn with_endpoint(
        pool: SqlitePool,
        client: GoogleClient,
        token_url: String,
        clock: Clock,
    ) -> Self {
        TokenSource {
            inner: Arc::new(TokenSourceInner {
                pool,
                client,
                token_url,
                clock,
                http: http_client(),
                cache: tokio::sync::Mutex::new(None),
            }),
        }
    }

    /// A valid access token, reusing the cached one until 60 s before it expires.
    pub async fn access_token(&self) -> Result<String, GmailError> {
        let inner = &self.inner;
        // Held across the refresh so concurrent callers share one request.
        let mut cache = inner.cache.lock().await;
        let now = (inner.clock)();
        if let Some(cached) = cache.as_ref()
            && now < cached.expires_at_ms - EXPIRY_MARGIN_MS
        {
            return Ok(cached.access_token.clone());
        }
        *cache = None;
        let (_email, refresh_token) = load_account(&inner.pool)
            .await
            .map_err(|e| GmailError::Http(format!("reading account: {e}")))?
            .ok_or(GmailError::NotConnected)?;
        let reply = post_token(
            &inner.http,
            &inner.token_url,
            &[
                ("grant_type", "refresh_token"),
                ("refresh_token", &refresh_token),
                ("client_id", &inner.client.client_id),
                ("client_secret", &inner.client.client_secret),
            ],
        )
        .await
        .map_err(|f| match f {
            TokenFailure::InvalidGrant => GmailError::NotConnected,
            TokenFailure::Other(msg) => GmailError::Http(msg),
        })?;
        let token = reply.access_token.clone();
        *cache = Some(CachedToken {
            access_token: reply.access_token,
            expires_at_ms: now + reply.expires_in * 1000,
        });
        Ok(token)
    }

    /// Drops the cached access token (e.g. after Gmail answers 401) so the next call refreshes.
    pub async fn forget(&self) {
        *self.inner.cache.lock().await = None;
    }
}

/// Where the sign-in talks to; tests point these at a local stub.
#[derive(Debug, Clone)]
pub struct Endpoints {
    pub auth: String,
    pub token: String,
    /// Gmail API base, e.g. `https://gmail.googleapis.com`.
    pub gmail: String,
}

impl Default for Endpoints {
    fn default() -> Self {
        Endpoints {
            auth: AUTH_URL.to_string(),
            token: TOKEN_URL.to_string(),
            gmail: GMAIL_BASE.to_string(),
        }
    }
}

/// `alfred-server google-login`: signs Dan in through the browser and saves the account.
pub async fn login(config: &Config, pool: &SqlitePool) -> anyhow::Result<()> {
    let client = config.google.clone().context(
        "GOOGLE_CLIENT_ID and GOOGLE_CLIENT_SECRET must both be set in .env to connect Gmail",
    )?;
    let email = login_with(
        &client,
        pool,
        &Endpoints::default(),
        open_in_browser,
        LOGIN_WAIT,
    )
    .await?;
    println!("Gmail connected as {email}.");
    Ok(())
}

fn open_in_browser(url: &str) {
    println!("Opening your browser to sign in to Google. If it doesn't open, visit:\n\n{url}\n");
    if let Err(e) = std::process::Command::new("open").arg(url).status() {
        println!("Couldn't open the browser ({e}); use the link above.");
    }
}

type CallbackResult = Result<String, String>;

struct CallbackState {
    expected_state: String,
    reply: Mutex<Option<oneshot::Sender<CallbackResult>>>,
}

#[derive(Deserialize)]
struct CallbackQuery {
    code: Option<String>,
    state: Option<String>,
    error: Option<String>,
}

async fn callback(
    State(st): State<Arc<CallbackState>>,
    Query(q): Query<CallbackQuery>,
) -> (StatusCode, Html<&'static str>) {
    let state_ok = q
        .state
        .as_deref()
        .is_some_and(|s| bool::from(s.as_bytes().ct_eq(st.expected_state.as_bytes())));
    let (result, page) = match (q.error, q.code) {
        // Not a sign-in reply (e.g. a browser prefetch): ignore, keep waiting.
        (None, None) => return (StatusCode::BAD_REQUEST, Html("Missing code.")),
        _ if !state_ok => (
            Err(
                "Sign-in state didn't match, so the reply was rejected. Run google-login again."
                    .to_string(),
            ),
            (
                StatusCode::BAD_REQUEST,
                Html("Sign-in rejected. Go back to the terminal."),
            ),
        ),
        (Some(err), _) => (
            Err(format!("Google sign-in was not completed ({err}).")),
            (
                StatusCode::OK,
                Html("Sign-in was not completed. Go back to the terminal."),
            ),
        ),
        (None, Some(code)) => (
            Ok(code),
            (
                StatusCode::OK,
                Html("Sign-in received. You can close this tab and go back to the terminal."),
            ),
        ),
    };
    if let Some(tx) = st.reply.lock().expect("callback lock").take() {
        let _ = tx.send(result);
    }
    page
}

/// The sign-in flow with injectable endpoints, browser opener and wait; returns the email.
pub async fn login_with<F>(
    client: &GoogleClient,
    pool: &SqlitePool,
    endpoints: &Endpoints,
    open: F,
    wait: Duration,
) -> anyhow::Result<String>
where
    F: FnOnce(&str),
{
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0")
        .await
        .context("starting the sign-in listener")?;
    let redirect_uri = format!("http://127.0.0.1:{}", listener.local_addr()?.port());
    let (verifier, challenge) = pkce_pair();
    let state = random_token();

    let (tx, rx) = oneshot::channel();
    let shared = Arc::new(CallbackState {
        expected_state: state.clone(),
        reply: Mutex::new(Some(tx)),
    });
    let router = Router::new().route("/", get(callback)).with_state(shared);
    let (stop_tx, stop_rx) = oneshot::channel::<()>();
    let server = tokio::spawn(async move {
        let _ = axum::serve(listener, router)
            .with_graceful_shutdown(async {
                let _ = stop_rx.await;
            })
            .await;
    });

    open(&auth_url_at(
        &endpoints.auth,
        &client.client_id,
        &redirect_uri,
        &challenge,
        &state,
    ));

    let outcome = tokio::time::timeout(wait, rx).await;
    // Let the browser get its page, then stop listening either way.
    let _ = stop_tx.send(());
    let _ = tokio::time::timeout(Duration::from_secs(2), server).await;
    let code = match outcome {
        Err(_) => bail!(
            "Timed out after {} s waiting for Google sign-in. Run google-login again.",
            wait.as_secs()
        ),
        Ok(Err(_)) => bail!("The sign-in listener stopped unexpectedly."),
        Ok(Ok(result)) => result.map_err(|msg| anyhow!(msg))?,
    };

    let http = http_client();
    let reply = post_token(
        &http,
        &endpoints.token,
        &[
            ("grant_type", "authorization_code"),
            ("code", &code),
            ("redirect_uri", &redirect_uri),
            ("client_id", &client.client_id),
            ("client_secret", &client.client_secret),
            ("code_verifier", &verifier),
        ],
    )
    .await
    .map_err(|f| match f {
        TokenFailure::InvalidGrant => {
            anyhow!("Google refused the sign-in code (invalid_grant). Run google-login again.")
        }
        TokenFailure::Other(msg) => anyhow!("Exchanging the sign-in code failed: {msg}"),
    })?;
    let refresh_token = reply
        .refresh_token
        .context("Google didn't return a refresh token. Remove Alfred's access in your Google account and run google-login again.")?;

    let email = fetch_email(&http, &endpoints.gmail, &reply.access_token).await?;
    save_account(pool, &email, &refresh_token, crate::store::now_ms()).await?;
    Ok(email)
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Profile {
    email_address: String,
}

async fn fetch_email(
    http: &reqwest::Client,
    gmail_base: &str,
    access_token: &str,
) -> anyhow::Result<String> {
    let res = http
        .get(format!("{gmail_base}/gmail/v1/users/me/profile"))
        .bearer_auth(access_token)
        .send()
        .await
        .map_err(|e| anyhow!("reading the Gmail profile failed: {}", e.without_url()))?;
    let status = res.status();
    if !status.is_success() {
        // Google's error message explains a 403 (API not enabled, scope not granted). The profile
        // endpoint's error body holds no mail content or tokens.
        let reason = res
            .json::<serde_json::Value>()
            .await
            .ok()
            .and_then(|v| v["error"]["message"].as_str().map(str::to_owned))
            .map(|m| format!(" ({m})"))
            .unwrap_or_default();
        bail!("reading the Gmail profile failed: {status}{reason}");
    }
    let profile: Profile = res.json().await.context("unexpected Gmail profile reply")?;
    Ok(profile.email_address)
}

// TokenSource is shared across tool handlers (Tasks 8-9).
const _: fn() = || {
    fn check<T: Send + Sync + Clone>() {}
    check::<TokenSource>();
};
