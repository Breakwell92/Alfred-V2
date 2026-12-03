use std::sync::Arc;

use alfred_server::store::{self, CreateOutcome, List};
use alfred_server::{AppState, app, open_memory_db};
use axum::body::Body;
use axum::http::{Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::{Value, json};
use sqlx::SqlitePool;
use tower::ServiceExt;

const TOKEN: &str = "0123456789abcdef0123456789abcdef";
const NEW_ID: &str = "0190a000-0000-7000-8000-000000000001";

async fn setup() -> (SqlitePool, AppState) {
    let pool = open_memory_db().await.unwrap();
    let state = AppState {
        pool: pool.clone(),
        token: Arc::from(TOKEN),
        tz: chrono_tz::Europe::London,
        gmail: None,
    };
    (pool, state)
}

async fn list(pool: &SqlitePool, name: &str) -> List {
    match store::create_list(pool, name).await.unwrap() {
        CreateOutcome::Created(l) => l,
        CreateOutcome::Exists(l) => l,
    }
}

async fn call(state: &AppState, req: Request<Body>) -> (StatusCode, Value) {
    let res = app(state.clone()).oneshot(req).await.unwrap();
    let status = res.status();
    let bytes = res.into_body().collect().await.unwrap().to_bytes();
    let v = serde_json::from_slice(&bytes).unwrap_or(Value::Null);
    (status, v)
}

async fn get(state: &AppState, since: i64) -> Value {
    let req = Request::get(format!("/api/sync?since={since}"))
        .header("authorization", format!("Bearer {TOKEN}"))
        .body(Body::empty())
        .unwrap();
    let (s, v) = call(state, req).await;
    assert_eq!(s, StatusCode::OK);
    v
}

async fn push_raw(state: &AppState, body: Value) -> (StatusCode, Value) {
    let req = Request::post("/api/sync")
        .header("authorization", format!("Bearer {TOKEN}"))
        .header("content-type", "application/json")
        .body(Body::from(body.to_string()))
        .unwrap();
    call(state, req).await
}

async fn push(state: &AppState, since: i64, items: Vec<Value>) -> Value {
    let (s, v) = push_raw(state, json!({ "since": since, "items": items })).await;
    assert_eq!(s, StatusCode::OK, "{v}");
    v
}

fn item(id: &str, list_id: &str, text: &str) -> Value {
    json!({
        "id": id, "list_id": list_id, "text": text, "done": false,
        "due_date": null, "notes": null, "position": 1.0, "deleted_at": null
    })
}

#[tokio::test]
async fn get_since_zero_returns_everything() {
    let (pool, state) = setup().await;
    let l = list(&pool, "Todo").await;
    store::add_item(&pool, &l.id, "a", None, None)
        .await
        .unwrap();
    let v = get(&state, 0).await;
    assert_eq!(v["lists"].as_array().unwrap().len(), 1);
    assert_eq!(v["items"].as_array().unwrap().len(), 1);
    assert_eq!(v["rev"], 2);
}

#[tokio::test]
async fn get_since_rev_returns_only_newer() {
    let (pool, state) = setup().await;
    let l = list(&pool, "Todo").await;
    store::add_item(&pool, &l.id, "a", None, None)
        .await
        .unwrap();
    store::add_item(&pool, &l.id, "b", None, None)
        .await
        .unwrap();
    let v = get(&state, 2).await;
    assert!(v["lists"].as_array().unwrap().is_empty());
    assert_eq!(v["items"].as_array().unwrap().len(), 1);
    assert_eq!(v["items"][0]["text"], "b");
    assert_eq!(v["rev"], 3);
    assert_eq!(get(&state, 3).await["rev"], 3);
}

#[tokio::test]
async fn push_new_item_inserts_with_client_id() {
    let (pool, state) = setup().await;
    let l = list(&pool, "Todo").await;
    let mut it = item(NEW_ID, &l.id, "milk");
    it["rev"] = json!(999);
    it["created_at"] = json!(1);
    it["updated_at"] = json!(1);
    let v = push(&state, 0, vec![it]).await;
    let items = v["items"].as_array().unwrap();
    assert_eq!(items.len(), 1);
    assert_eq!(items[0]["id"], NEW_ID);
    assert_eq!(items[0]["rev"], 2);
    assert_ne!(items[0]["created_at"], 1);
    assert_eq!(v["rev"], 2);
}

#[tokio::test]
async fn push_edit_applies_and_bumps_rev() {
    let (pool, state) = setup().await;
    let l = list(&pool, "Todo").await;
    let i = store::add_item(&pool, &l.id, "milk", None, None)
        .await
        .unwrap();
    let mut it = item(&i.id, &l.id, "oat milk");
    it["done"] = json!(true);
    it["position"] = json!(i.position);
    let v = push(&state, i.rev, vec![it]).await;
    let items = v["items"].as_array().unwrap();
    assert_eq!(items.len(), 1);
    assert_eq!(items[0]["text"], "oat milk");
    assert_eq!(items[0]["done"], true);
    assert_eq!(items[0]["rev"], i.rev + 1);
}

#[tokio::test]
async fn push_to_tombstoned_item_ignored() {
    let (pool, state) = setup().await;
    let l = list(&pool, "Todo").await;
    let i = store::add_item(&pool, &l.id, "milk", None, None)
        .await
        .unwrap();
    store::delete_item(&pool, &i.id).await.unwrap();
    let (max, ..) = store::changes_since(&pool, 0).await.unwrap();
    let v = push(&state, max, vec![item(&i.id, &l.id, "resurrect")]).await;
    assert!(v["items"].as_array().unwrap().is_empty());
    assert_eq!(v["rev"], max);
    let all = get(&state, 0).await;
    assert_eq!(all["items"][0]["text"], "milk");
    assert!(all["items"][0]["deleted_at"].is_number());
}

#[tokio::test]
async fn push_to_item_in_deleted_list_ignored() {
    let (pool, state) = setup().await;
    let l = list(&pool, "Todo").await;
    store::delete_list(&pool, &l.id).await.unwrap();
    let (max, ..) = store::changes_since(&pool, 0).await.unwrap();
    let v = push(&state, max, vec![item(NEW_ID, &l.id, "x")]).await;
    assert!(v["items"].as_array().unwrap().is_empty());
    // unknown list too
    let v = push(
        &state,
        max,
        vec![item(
            "0190a000-0000-7000-8000-000000000002",
            "0190a000-0000-7000-8000-0000000000ff",
            "y",
        )],
    )
    .await;
    assert!(v["items"].as_array().unwrap().is_empty());
    assert_eq!(v["rev"], max);
}

#[tokio::test]
async fn replayed_push_is_idempotent() {
    let (pool, state) = setup().await;
    let l = list(&pool, "Todo").await;
    let it = item(NEW_ID, &l.id, "milk");
    let first = push(&state, 0, vec![it.clone()]).await;
    let rev1 = first["rev"].as_i64().unwrap();
    let second = push(&state, rev1, vec![it]).await;
    assert!(second["items"].as_array().unwrap().is_empty());
    assert_eq!(second["rev"], rev1);
    assert_eq!(get(&state, 0).await["items"].as_array().unwrap().len(), 1);
}

#[tokio::test]
async fn push_delete_tombstones() {
    let (pool, state) = setup().await;
    let l = list(&pool, "Todo").await;
    let i = store::add_item(&pool, &l.id, "milk", None, None)
        .await
        .unwrap();
    let mut it = item(&i.id, &l.id, "milk");
    it["deleted_at"] = json!(5);
    let v = push(&state, i.rev, vec![it.clone()]).await;
    let items = v["items"].as_array().unwrap();
    assert_eq!(items.len(), 1);
    assert!(items[0]["deleted_at"].is_number());
    assert_ne!(items[0]["deleted_at"], 5);
    let rev = v["rev"].as_i64().unwrap();
    // replay of the delete is a no-op
    let again = push(&state, rev, vec![it]).await;
    assert!(again["items"].as_array().unwrap().is_empty());
}

#[tokio::test]
async fn push_validation_rejects_whole_push() {
    let (pool, state) = setup().await;
    let l = list(&pool, "Todo").await;
    let good = item(NEW_ID, &l.id, "ok");
    for bad in [
        item("not-a-uuid", &l.id, "x"),
        item("0190a000-0000-7000-8000-000000000003", &l.id, "   "),
        {
            let mut b = item("0190a000-0000-7000-8000-000000000004", &l.id, "x");
            b["due_date"] = json!("tomorrow");
            b
        },
    ] {
        let (s, _) = push_raw(&state, json!({"since": 0, "items": [good.clone(), bad]})).await;
        assert_eq!(s, StatusCode::BAD_REQUEST);
    }
    assert_eq!(get(&state, 0).await["items"].as_array().unwrap().len(), 0);
}

#[tokio::test]
async fn sync_requires_token() {
    let (_pool, state) = setup().await;
    let (s, _) = call(
        &state,
        Request::get("/api/sync?since=0")
            .body(Body::empty())
            .unwrap(),
    )
    .await;
    assert_eq!(s, StatusCode::UNAUTHORIZED);
    let (s, _) = call(
        &state,
        Request::post("/api/sync")
            .header("content-type", "application/json")
            .body(Body::from(r#"{"since":0,"items":[]}"#))
            .unwrap(),
    )
    .await;
    assert_eq!(s, StatusCode::UNAUTHORIZED);
}
