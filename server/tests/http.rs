use std::sync::Arc;

use alfred_server::{AppState, Config, app, open_memory_db};
use axum::body::Body;
use axum::http::{Request, StatusCode};
use http_body_util::BodyExt;
use tower::ServiceExt;

const TOKEN: &str = "0123456789abcdef0123456789abcdef";

async fn test_app() -> axum::Router {
    app(AppState {
        pool: open_memory_db().await.unwrap(),
        token: Arc::from(TOKEN),
        tz: chrono_tz::Europe::London,
        gmail: None,
    })
}

async fn body_bytes(res: axum::response::Response) -> Vec<u8> {
    res.into_body().collect().await.unwrap().to_bytes().to_vec()
}

#[tokio::test]
async fn health_needs_no_token() {
    let res = test_app()
        .await
        .oneshot(Request::get("/health").body(Body::empty()).unwrap())
        .await
        .unwrap();
    assert_eq!(res.status(), StatusCode::OK);
    assert_eq!(body_bytes(res).await, b"ok");
}

#[tokio::test]
async fn missing_token_is_401_empty_body() {
    let res = test_app()
        .await
        .oneshot(
            Request::get("/api/sync?since=0")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(res.status(), StatusCode::UNAUTHORIZED);
    assert!(body_bytes(res).await.is_empty());
}

#[tokio::test]
async fn wrong_token_is_401() {
    let res = test_app()
        .await
        .oneshot(
            Request::get("/api/sync?since=0")
                .header("authorization", "Bearer nope-nope-nope-nope-nope-nope-no")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(res.status(), StatusCode::UNAUTHORIZED);
    assert!(body_bytes(res).await.is_empty());
}

#[tokio::test]
async fn right_token_passes_auth() {
    let res = test_app()
        .await
        .oneshot(
            Request::get("/api/sync?since=0")
                .header("authorization", format!("Bearer {TOKEN}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(res.status(), StatusCode::OK);
}

#[tokio::test]
async fn schema_has_rev_counter() {
    let pool = open_memory_db().await.unwrap();
    let rev: i64 = sqlx::query_scalar("SELECT value FROM meta WHERE key = 'rev'")
        .fetch_one(&pool)
        .await
        .unwrap();
    assert_eq!(rev, 0);
}

#[test]
fn config_rejects_short_token() {
    assert!(Config::from_parts(None, Some("0123456789"), None, None).is_err());
    assert!(Config::from_parts(None, None, None, None).is_err());
    assert!(Config::from_parts(None, Some(TOKEN), None, None).is_ok());
}

#[test]
fn config_tz_defaults_to_london_and_rejects_nonsense() {
    let c = Config::from_parts(None, Some(TOKEN), None, None).unwrap();
    assert_eq!(c.tz, chrono_tz::Europe::London);
    let c = Config::from_parts(None, Some(TOKEN), None, Some("America/New_York")).unwrap();
    assert_eq!(c.tz, chrono_tz::America::New_York);
    assert!(Config::from_parts(None, Some(TOKEN), None, Some("Mars/Base")).is_err());
}

#[test]
fn config_rejects_placeholder_token() {
    assert!(
        Config::from_parts(
            None,
            Some("replace-me-with-a-long-random-secret-0000"),
            None,
            None
        )
        .is_err()
    );
}

#[test]
fn config_rejects_non_loopback_bind() {
    assert!(Config::from_parts(Some("0.0.0.0:8787"), Some(TOKEN), None, None).is_err());
    assert!(Config::from_parts(Some("192.168.1.5:8787"), Some(TOKEN), None, None).is_err());
    assert!(Config::from_parts(Some("127.0.0.1:8787"), Some(TOKEN), None, None).is_ok());
    assert!(Config::from_parts(Some("[::1]:8787"), Some(TOKEN), None, None).is_ok());
}

#[tokio::test]
async fn empty_configured_token_rejects_everything() {
    let app = app(AppState {
        pool: open_memory_db().await.unwrap(),
        token: Arc::from(""),
        tz: chrono_tz::Europe::London,
        gmail: None,
    });
    let res = app
        .oneshot(
            Request::get("/api/sync?since=0")
                .header("authorization", "Bearer ")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(res.status(), StatusCode::UNAUTHORIZED);
}
