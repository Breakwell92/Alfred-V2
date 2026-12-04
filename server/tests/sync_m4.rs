use std::sync::Arc;

use alfred_server::reminders::{self, NewReminder};
use alfred_server::{AppState, app, open_memory_db};
use axum::body::Body;
use axum::http::{Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::{Value, json};
use sqlx::SqlitePool;
use tower::ServiceExt;

const TOKEN: &str = "0123456789abcdef0123456789abcdef";
const R1: &str = "0190a000-0000-7000-8000-0000000000e1";
const P1: &str = "0190a000-0000-7000-8000-0000000000a1";
const P2: &str = "0190a000-0000-7000-8000-0000000000a2";
/// 2026-07-01 09:00 BST = 08:00 UTC.
const JULY_9AM_MS: i64 = 1_782_892_800_000;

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

async fn call(state: &AppState, req: Request<Body>) -> (StatusCode, Value) {
    let res = app(state.clone()).oneshot(req).await.unwrap();
    let status = res.status();
    let bytes = res.into_body().collect().await.unwrap().to_bytes();
    (
        status,
        serde_json::from_slice(&bytes).unwrap_or(Value::Null),
    )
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

async fn push(state: &AppState, body: Value) -> Value {
    let (s, v) = push_raw(state, body).await;
    assert_eq!(s, StatusCode::OK, "{v}");
    v
}

fn reminder(id: &str, text: &str, due_local: &str) -> Value {
    json!({
        "id": id, "text": text, "anchor_local": due_local, "due_local": due_local,
        "due_at": 0, "repeat": "none", "person_id": null, "snoozed_until": null,
        "done_at": null, "deleted_at": null
    })
}

fn find<'a>(v: &'a Value, id: &str) -> &'a Value {
    v["reminders"]
        .as_array()
        .unwrap_or_else(|| panic!("no reminders in {v}"))
        .iter()
        .find(|r| r["id"] == id)
        .unwrap_or_else(|| panic!("{id} not in {v}"))
}

fn person(id: &str, name: &str) -> Value {
    json!({
        "id": id, "name": name, "nicknames": [], "relationship": null,
        "birthday_month": null, "birthday_day": null, "birthday_year": null,
        "notes": null, "deleted_at": null
    })
}

#[tokio::test]
async fn pull_includes_reminders_since_rev() {
    let (pool, state) = setup().await;
    let r = reminders::add_reminder(
        &pool,
        chrono_tz::Europe::London,
        NewReminder {
            text: "ring Kate".into(),
            when_local: "2030-07-01T09:00".into(),
            repeat: "none".into(),
            person_id: None,
        },
        0,
    )
    .await
    .unwrap();
    let v = get(&state, 0).await;
    assert_eq!(find(&v, &r.id)["text"], "ring Kate");
    assert_eq!(v["rev"], r.rev);
    let v = get(&state, r.rev).await;
    assert!(v["reminders"].as_array().unwrap().is_empty());
}

#[tokio::test]
async fn push_new_reminder_created() {
    let (_pool, state) = setup().await;
    let v = push(
        &state,
        json!({"since": 0, "reminders": [reminder(R1, "  pay rent ", "2026-07-01T09:00")]}),
    )
    .await;
    let r = find(&v, R1);
    assert_eq!(r["text"], "pay rent");
    assert_eq!(r["due_at"], JULY_9AM_MS);
    assert_eq!(r["repeat"], "none");
    assert!(r["rev"].as_i64().unwrap() > 0);
}

#[tokio::test]
async fn push_done_sets_done_at() {
    let (_pool, state) = setup().await;
    push(
        &state,
        json!({"since": 0, "reminders": [reminder(R1, "x", "2026-07-01T09:00")]}),
    )
    .await;
    let mut done = reminder(R1, "x", "2026-07-01T09:00");
    done["done_at"] = json!(5);
    let v = push(&state, json!({"since": 0, "reminders": [done]})).await;
    let d = find(&v, R1)["done_at"].as_i64().unwrap();
    assert!(d > 1_000_000_000_000, "server stamps its own time, got {d}");
}

#[tokio::test]
async fn push_advanced_repeat_updates_due_and_rederives_due_at() {
    let (_pool, state) = setup().await;
    let mut r = reminder(R1, "bins", "2026-06-24T09:00");
    r["repeat"] = json!("weekly");
    push(&state, json!({"since": 0, "reminders": [r]})).await;
    let mut adv = reminder(R1, "bins", "2026-07-01T09:00");
    adv["anchor_local"] = json!("2026-06-24T09:00");
    adv["repeat"] = json!("weekly");
    adv["due_at"] = json!(123);
    let v = push(&state, json!({"since": 0, "reminders": [adv]})).await;
    let r = find(&v, R1);
    assert_eq!(r["due_local"], "2026-07-01T09:00");
    assert_eq!(r["due_at"], JULY_9AM_MS);
    assert_eq!(r["anchor_local"], "2026-06-24T09:00");
}

#[tokio::test]
async fn push_after_server_cancel_is_ignored_tombstone_wins() {
    let (pool, state) = setup().await;
    let r = reminders::add_reminder(
        &pool,
        chrono_tz::Europe::London,
        NewReminder {
            text: "old".into(),
            when_local: "2030-07-01T09:00".into(),
            repeat: "none".into(),
            person_id: None,
        },
        0,
    )
    .await
    .unwrap();
    reminders::cancel(&pool, &r.id).await.unwrap();
    let v = push(
        &state,
        json!({"since": 0, "reminders": [reminder(&r.id, "revived", "2030-08-01T09:00")]}),
    )
    .await;
    let got = find(&v, &r.id);
    assert_eq!(got["text"], "old");
    assert!(got["deleted_at"].is_i64());
}

#[tokio::test]
async fn replayed_push_is_idempotent() {
    let (_pool, state) = setup().await;
    let body = json!({"since": 0, "reminders": [reminder(R1, "x", "2026-07-01T09:00")]});
    let first = push(&state, body.clone()).await;
    let second = push(&state, body).await;
    assert_eq!(first["rev"], second["rev"]);
    assert_eq!(find(&first, R1)["rev"], find(&second, R1)["rev"]);
}

#[tokio::test]
async fn push_with_merged_person_id_points_at_survivor() {
    let (_pool, state) = setup().await;
    push(&state, json!({"since": 0, "people": [person(P1, "Kate")]})).await;
    // Same name, new id: merged into P1, P2 becomes a tombstone redirecting to it.
    push(&state, json!({"since": 0, "people": [person(P2, "Kate")]})).await;
    let mut r = reminder(R1, "ring her", "2026-07-01T09:00");
    r["person_id"] = json!(P2);
    let v = push(&state, json!({"since": 0, "reminders": [r]})).await;
    assert_eq!(find(&v, R1)["person_id"], P1);
}

#[tokio::test]
async fn unknown_person_becomes_null() {
    let (_pool, state) = setup().await;
    let mut r = reminder(R1, "ring", "2026-07-01T09:00");
    r["person_id"] = json!(P1);
    let v = push(&state, json!({"since": 0, "reminders": [r]})).await;
    assert!(find(&v, R1)["person_id"].is_null());
}

#[tokio::test]
async fn bad_repeat_is_400() {
    let (_pool, state) = setup().await;
    let mut r = reminder(R1, "x", "2026-07-01T09:00");
    r["repeat"] = json!("fortnightly");
    let (s, _) = push_raw(&state, json!({"since": 0, "reminders": [r]})).await;
    assert_eq!(s, StatusCode::BAD_REQUEST);
}

#[tokio::test]
async fn bad_due_local_is_400_and_null_reminders_is_ok() {
    let (_pool, state) = setup().await;
    let (s, _) = push_raw(
        &state,
        json!({"since": 0, "reminders": [reminder(R1, "x", "tomorrow")]}),
    )
    .await;
    assert_eq!(s, StatusCode::BAD_REQUEST);
    let (s, _) = push_raw(&state, json!({"since": 0, "reminders": null})).await;
    assert_eq!(s, StatusCode::OK);
}

#[tokio::test]
async fn push_due_local_in_spring_gap_is_stored_as_pushed() {
    // 01:30 doesn't exist on 28 March 2027; due_at moves forward by the gap but the stored
    // naive time stays 01:30, so the next occurrence isn't shifted an hour for good.
    let (_pool, state) = setup().await;
    let mut r = reminder(R1, "pills", "2027-03-28T01:30");
    r["anchor_local"] = json!("2027-03-27T01:30");
    r["repeat"] = json!("daily");
    let v = push(&state, json!({"since": 0, "reminders": [r.clone()]})).await;
    let got = find(&v, R1);
    assert_eq!(got["due_local"], "2027-03-28T01:30");
    assert_eq!(got["anchor_local"], "2027-03-27T01:30");
    let gap_ms = alfred_server::time::parse_local("2027-03-28T01:30", chrono_tz::Europe::London)
        .unwrap()
        .1;
    assert_eq!(got["due_at"], gap_ms);
    // Pushing the same row again is unchanged (no new rev).
    let rev = got["rev"].clone();
    let v = push(&state, json!({"since": 0, "reminders": [r]})).await;
    assert_eq!(find(&v, R1)["rev"], rev);
}
