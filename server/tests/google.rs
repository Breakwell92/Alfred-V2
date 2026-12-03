use std::collections::HashMap;
use std::sync::atomic::{AtomicI64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use alfred_server::config::GoogleClient;
use alfred_server::google::{self, Endpoints, GmailError, SCOPE_READONLY, SCOPE_SEND, TokenSource};
use alfred_server::open_memory_db;
use axum::extract::{Form, State};
use axum::http::{HeaderMap, StatusCode};
use axum::routing::{get, post};
use axum::{Json, Router};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use serde_json::{Value, json};
use sha2::{Digest, Sha256};

const NOW: i64 = 1_800_000_000_000;

fn client() -> GoogleClient {
    GoogleClient {
        client_id: "test-client.apps.googleusercontent.com".into(),
        client_secret: "test-secret".into(),
    }
}

fn query_of(url: &str) -> HashMap<String, String> {
    url::Url::parse(url)
        .unwrap()
        .query_pairs()
        .map(|(k, v)| (k.into_owned(), v.into_owned()))
        .collect()
}

/// What the stub Google saw and how it should answer.
#[derive(Clone, Default)]
struct Stub {
    token_calls: Arc<AtomicUsize>,
    forms: Arc<Mutex<Vec<HashMap<String, String>>>>,
    /// When set, the token endpoint answers 400 with this OAuth error code.
    fail_with: Option<&'static str>,
}

async fn token_endpoint(
    State(stub): State<Stub>,
    Form(form): Form<HashMap<String, String>>,
) -> (StatusCode, Json<Value>) {
    let n = stub.token_calls.fetch_add(1, Ordering::SeqCst) + 1;
    stub.forms.lock().unwrap().push(form.clone());
    if let Some(code) = stub.fail_with {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({"error": code, "error_description": "Token has been expired or revoked."})),
        );
    }
    let mut body = json!({
        "access_token": format!("access-{n}"),
        "expires_in": 3600,
        "token_type": "Bearer",
    });
    if form.get("grant_type").map(String::as_str) == Some("authorization_code") {
        body["refresh_token"] = json!("refresh-from-login");
    }
    (StatusCode::OK, Json(body))
}

async fn profile_endpoint(headers: HeaderMap) -> (StatusCode, Json<Value>) {
    let auth = headers
        .get("authorization")
        .and_then(|v| v.to_str().ok())
        .unwrap_or_default();
    if !auth.starts_with("Bearer access-") {
        return (StatusCode::UNAUTHORIZED, Json(json!({})));
    }
    (
        StatusCode::OK,
        Json(json!({"emailAddress": "dan@example.com", "messagesTotal": 1})),
    )
}

/// Starts a stub Google on a spare local port; returns its base URL.
async fn start_stub(stub: Stub) -> String {
    let router = Router::new()
        .route("/token", post(token_endpoint))
        .route("/gmail/v1/users/me/profile", get(profile_endpoint))
        .with_state(stub);
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    tokio::spawn(async move { axum::serve(listener, router).await.unwrap() });
    format!("http://{addr}")
}

fn endpoints(base: &str) -> Endpoints {
    Endpoints {
        auth: "https://accounts.example.test/auth".into(),
        token: format!("{base}/token"),
        gmail: base.to_string(),
    }
}

#[tokio::test]
async fn save_then_load_replaces_row() {
    let pool = open_memory_db().await.unwrap();
    assert_eq!(google::load_account(&pool).await.unwrap(), None);
    google::save_account(&pool, "old@example.com", "refresh-1", NOW)
        .await
        .unwrap();
    google::save_account(&pool, "dan@example.com", "refresh-2", NOW + 1)
        .await
        .unwrap();
    assert_eq!(
        google::load_account(&pool).await.unwrap(),
        Some(("dan@example.com".to_string(), "refresh-2".to_string()))
    );
    let (rows, updated): (i64, i64) =
        sqlx::query_as("SELECT COUNT(*), MAX(updated_at) FROM google_account")
            .fetch_one(&pool)
            .await
            .unwrap();
    assert_eq!((rows, updated), (1, NOW + 1));
}

#[test]
fn auth_url_has_offline_consent_pkce_and_both_scopes() {
    let url = google::auth_url(
        "id-123",
        "http://127.0.0.1:5555",
        "challenge-abc",
        "state-xyz",
    );
    assert!(url.starts_with("https://accounts.google.com/o/oauth2/v2/auth?"));
    let q = query_of(&url);
    assert_eq!(q["client_id"], "id-123");
    assert_eq!(q["redirect_uri"], "http://127.0.0.1:5555");
    assert_eq!(q["response_type"], "code");
    assert_eq!(q["access_type"], "offline");
    assert_eq!(q["prompt"], "consent");
    assert_eq!(q["code_challenge"], "challenge-abc");
    assert_eq!(q["code_challenge_method"], "S256");
    assert_eq!(q["state"], "state-xyz");
    let scopes: Vec<&str> = q["scope"].split(' ').collect();
    assert_eq!(scopes, vec![SCOPE_READONLY, SCOPE_SEND]);
    assert_eq!(
        SCOPE_READONLY,
        "https://www.googleapis.com/auth/gmail.readonly"
    );
    assert_eq!(SCOPE_SEND, "https://www.googleapis.com/auth/gmail.send");
}

#[test]
fn pkce_challenge_is_s256_of_verifier() {
    let (verifier, challenge) = google::pkce_pair();
    assert!((43..=128).contains(&verifier.len()), "{}", verifier.len());
    assert!(
        verifier
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || "-._~".contains(c))
    );
    let expected = URL_SAFE_NO_PAD.encode(Sha256::digest(verifier.as_bytes()));
    assert_eq!(challenge, expected);
    let (other, _) = google::pkce_pair();
    assert_ne!(verifier, other, "verifiers must be random");
}

#[tokio::test]
async fn no_account_is_not_connected() {
    let pool = open_memory_db().await.unwrap();
    let stub = Stub::default();
    let base = start_stub(stub.clone()).await;
    let source =
        TokenSource::with_endpoint(pool, client(), format!("{base}/token"), Arc::new(|| NOW));
    let err = source.access_token().await.unwrap_err();
    assert_eq!(err, GmailError::NotConnected);
    assert_eq!(
        err.to_string(),
        "Gmail isn't connected. Run google-login on the Mac."
    );
    assert_eq!(stub.token_calls.load(Ordering::SeqCst), 0);
}

#[tokio::test]
async fn token_cached_until_near_expiry() {
    let pool = open_memory_db().await.unwrap();
    google::save_account(&pool, "dan@example.com", "refresh-saved", NOW)
        .await
        .unwrap();
    let stub = Stub::default();
    let base = start_stub(stub.clone()).await;
    let now = Arc::new(AtomicI64::new(NOW));
    let clock_now = now.clone();
    let source = TokenSource::with_endpoint(
        pool,
        client(),
        format!("{base}/token"),
        Arc::new(move || clock_now.load(Ordering::SeqCst)),
    );

    assert_eq!(source.access_token().await.unwrap(), "access-1");
    let shared = source.clone();
    now.store(NOW + 3_000_000, Ordering::SeqCst); // 50 min later, still > 60 s left
    assert_eq!(shared.access_token().await.unwrap(), "access-1");
    assert_eq!(stub.token_calls.load(Ordering::SeqCst), 1);

    now.store(NOW + 3_541_000, Ordering::SeqCst); // 59 s before expiry
    assert_eq!(source.access_token().await.unwrap(), "access-2");
    assert_eq!(stub.token_calls.load(Ordering::SeqCst), 2);

    let form = stub.forms.lock().unwrap()[0].clone();
    assert_eq!(form["grant_type"], "refresh_token");
    assert_eq!(form["refresh_token"], "refresh-saved");
    assert_eq!(form["client_id"], "test-client.apps.googleusercontent.com");
    assert_eq!(form["client_secret"], "test-secret");
}

#[tokio::test]
async fn invalid_grant_is_not_connected() {
    let pool = open_memory_db().await.unwrap();
    google::save_account(&pool, "dan@example.com", "revoked", NOW)
        .await
        .unwrap();
    let stub = Stub {
        fail_with: Some("invalid_grant"),
        ..Stub::default()
    };
    let base = start_stub(stub.clone()).await;
    let source =
        TokenSource::with_endpoint(pool, client(), format!("{base}/token"), Arc::new(|| NOW));
    assert_eq!(
        source.access_token().await.unwrap_err(),
        GmailError::NotConnected
    );
}

#[tokio::test]
async fn other_token_errors_are_http_without_secrets() {
    let pool = open_memory_db().await.unwrap();
    google::save_account(&pool, "dan@example.com", "refresh-saved", NOW)
        .await
        .unwrap();
    let stub = Stub {
        fail_with: Some("invalid_client"),
        ..Stub::default()
    };
    let base = start_stub(stub.clone()).await;
    let source =
        TokenSource::with_endpoint(pool, client(), format!("{base}/token"), Arc::new(|| NOW));
    let err = source.access_token().await.unwrap_err();
    let GmailError::Http(msg) = &err else {
        panic!("expected Http, got {err:?}");
    };
    assert!(msg.contains("invalid_client"), "{msg}");
    assert!(!msg.contains("refresh-saved") && !msg.contains("test-secret"));
}

#[test]
fn google_client_needs_both_values() {
    assert!(GoogleClient::from_parts(None, None).is_none());
    assert!(GoogleClient::from_parts(Some("id"), None).is_none());
    assert!(GoogleClient::from_parts(Some("id"), Some("")).is_none());
    assert!(GoogleClient::from_parts(Some("  "), Some("secret")).is_none());
    let c = GoogleClient::from_parts(Some("id"), Some("s3cr3t-value")).unwrap();
    assert_eq!(
        (c.client_id.as_str(), c.client_secret.as_str()),
        ("id", "s3cr3t-value")
    );
    let shown = format!("{c:?}");
    assert!(!shown.contains("s3cr3t-value"), "{shown}");
}

/// Plays the browser: follows the auth URL's redirect back to the loopback listener.
fn browser(state_override: Option<&'static str>) -> impl FnOnce(&str) + Send + 'static {
    move |auth_url: &str| {
        let q = query_of(auth_url);
        let state = state_override
            .map(str::to_string)
            .unwrap_or(q["state"].clone());
        let mut redirect = url::Url::parse(&q["redirect_uri"]).unwrap();
        redirect
            .query_pairs_mut()
            .append_pair("code", "auth-code-1")
            .append_pair("state", &state);
        tokio::spawn(async move {
            let _ = reqwest::get(redirect.as_str()).await;
        });
    }
}

#[tokio::test]
async fn login_exchanges_code_with_verifier_and_saves_account() {
    let pool = open_memory_db().await.unwrap();
    let stub = Stub::default();
    let base = start_stub(stub.clone()).await;
    let seen_url = Arc::new(Mutex::new(String::new()));
    let seen = seen_url.clone();
    let play = browser(None);
    let email = google::login_with(
        &client(),
        &pool,
        &endpoints(&base),
        move |url: &str| {
            *seen.lock().unwrap() = url.to_string();
            play(url)
        },
        Duration::from_secs(5),
    )
    .await
    .unwrap();
    assert_eq!(email, "dan@example.com");
    assert_eq!(
        google::load_account(&pool).await.unwrap(),
        Some(("dan@example.com".into(), "refresh-from-login".into()))
    );

    let auth = query_of(&seen_url.lock().unwrap());
    let form = stub.forms.lock().unwrap()[0].clone();
    assert_eq!(form["grant_type"], "authorization_code");
    assert_eq!(form["code"], "auth-code-1");
    assert_eq!(form["redirect_uri"], auth["redirect_uri"]);
    assert!(auth["redirect_uri"].starts_with("http://127.0.0.1:"));
    let expected = URL_SAFE_NO_PAD.encode(Sha256::digest(form["code_verifier"].as_bytes()));
    assert_eq!(auth["code_challenge"], expected);
}

#[tokio::test]
async fn login_rejects_mismatched_state() {
    let pool = open_memory_db().await.unwrap();
    let stub = Stub::default();
    let base = start_stub(stub.clone()).await;
    let err = google::login_with(
        &client(),
        &pool,
        &endpoints(&base),
        browser(Some("forged")),
        Duration::from_secs(5),
    )
    .await
    .unwrap_err();
    assert!(err.to_string().contains("state"), "{err}");
    assert_eq!(stub.token_calls.load(Ordering::SeqCst), 0);
    assert_eq!(google::load_account(&pool).await.unwrap(), None);
}

#[tokio::test]
async fn login_times_out_with_clear_message() {
    let pool = open_memory_db().await.unwrap();
    let err = google::login_with(
        &client(),
        &pool,
        &endpoints("http://127.0.0.1:9"),
        |_url: &str| {},
        Duration::from_millis(200),
    )
    .await
    .unwrap_err();
    assert!(err.to_string().contains("Timed out"), "{err}");
}
