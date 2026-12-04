use std::sync::Arc;

use alfred_server::facts::{self, UpsertOutcome};
use alfred_server::people::{self, AddOutcome, NewPerson, Person};
use alfred_server::store::{self, CreateOutcome};
use alfred_server::{AppState, app, open_memory_db};
use axum::body::Body;
use axum::http::{Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::{Value, json};
use sqlx::SqlitePool;
use tower::ServiceExt;

const TOKEN: &str = "0123456789abcdef0123456789abcdef";
const P1: &str = "0190a000-0000-7000-8000-0000000000a1";
const P2: &str = "0190a000-0000-7000-8000-0000000000a2";
const G1: &str = "0190a000-0000-7000-8000-0000000000b1";
const G2: &str = "0190a000-0000-7000-8000-0000000000b2";
const F1: &str = "0190a000-0000-7000-8000-0000000000c1";
const F2: &str = "0190a000-0000-7000-8000-0000000000c2";
const I1: &str = "0190a000-0000-7000-8000-0000000000d1";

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

async fn push(state: &AppState, body: Value) -> Value {
    let (s, v) = push_raw(state, body).await;
    assert_eq!(s, StatusCode::OK, "{v}");
    v
}

fn arr<'a>(v: &'a Value, k: &str) -> &'a Vec<Value> {
    v[k].as_array()
        .unwrap_or_else(|| panic!("{k} missing in {v}"))
}

fn find<'a>(v: &'a Value, k: &str, id: &str) -> &'a Value {
    arr(v, k)
        .iter()
        .find(|r| r["id"] == id)
        .unwrap_or_else(|| panic!("{id} not in {k}: {v}"))
}

fn person(id: &str, name: &str) -> Value {
    json!({
        "id": id, "name": name, "nicknames": [], "relationship": null,
        "birthday_month": null, "birthday_day": null, "birthday_year": null,
        "notes": null, "deleted_at": null
    })
}

fn gift(id: &str, person_id: &str, idea: &str) -> Value {
    json!({
        "id": id, "person_id": person_id, "idea": idea, "notes": null,
        "bought": false, "deleted_at": null
    })
}

fn fact(id: &str, key: &str, value: &str) -> Value {
    json!({
        "id": id, "key": key, "value": value, "person_id": null,
        "source": "said", "pinned": false, "deleted_at": null
    })
}

async fn add(pool: &SqlitePool, name: &str) -> Person {
    match people::add_person(
        pool,
        NewPerson {
            name: name.into(),
            ..Default::default()
        },
    )
    .await
    .unwrap()
    {
        AddOutcome::Added(p) | AddOutcome::Exists(p) => p,
    }
}

async fn put_fact(pool: &SqlitePool, key: &str, value: &str) -> facts::Fact {
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await.unwrap();
    let o = facts::upsert_fact(&mut tx, key, value, None, "said", None)
        .await
        .unwrap();
    tx.commit().await.unwrap();
    match o {
        UpsertOutcome::Created(f) | UpsertOutcome::Updated(f) | UpsertOutcome::Unchanged(f) => f,
    }
}

async fn history(pool: &SqlitePool, key: &str) -> Vec<String> {
    let hits = facts::search_facts(pool, key).await.unwrap();
    hits.into_iter()
        .find(|(f, _)| f.key == key)
        .map(|(_, h)| h.into_iter().map(|e| e.value).collect())
        .unwrap_or_default()
}

#[tokio::test]
async fn get_includes_new_entities() {
    let (pool, state) = setup().await;
    let kate = add(&pool, "Kate").await;
    people::add_gift_idea(&pool, &kate.id, "scarf", None)
        .await
        .unwrap();
    let f = put_fact(&pool, "car_reg", "AB12 CDE").await;
    let v = get(&state, 0).await;
    assert_eq!(arr(&v, "people").len(), 1);
    assert_eq!(arr(&v, "gift_ideas").len(), 1);
    assert_eq!(arr(&v, "facts").len(), 1);
    assert!(arr(&v, "lists").is_empty() && arr(&v, "items").is_empty());
    assert_eq!(v["rev"], f.rev);
    assert_eq!(v["people"][0]["nicknames"], json!([]));
    assert_eq!(v["facts"][0]["source"], "said");
    assert_eq!(v["facts"][0]["pinned"], false);
    let none = get(&state, f.rev).await;
    assert!(arr(&none, "people").is_empty() && arr(&none, "facts").is_empty());
    assert_eq!(none["rev"], f.rev);
}

#[tokio::test]
async fn push_person_roundtrip() {
    let (pool, state) = setup().await;
    let mut p = person(P1, "Kate");
    p["nicknames"] = json!(["Katie"]);
    p["relationship"] = json!("sister");
    p["birthday_month"] = json!(3);
    p["birthday_day"] = json!(14);
    p["rev"] = json!(999);
    p["created_at"] = json!(1);
    let v = push(
        &state,
        json!({"since": 0, "people": [p], "gift_ideas": [gift(G1, P1, "scarf")]}),
    )
    .await;
    let got = find(&v, "people", P1);
    assert_eq!(got["name"], "Kate");
    assert_eq!(got["nicknames"], json!(["Katie"]));
    assert_eq!(got["relationship"], "sister");
    assert_eq!(got["birthday_month"], 3);
    assert_eq!(got["birthday_year"], Value::Null);
    assert_eq!(got["rev"], 1);
    assert_ne!(got["created_at"], 1);
    assert_eq!(find(&v, "gift_ideas", G1)["person_id"], P1);
    assert_eq!(v["rev"], 2);
    // edit, then delete cascades to the gift idea
    let mut e = person(P1, "Kate");
    e["relationship"] = json!("big sister");
    let v = push(&state, json!({"since": 2, "people": [e]})).await;
    assert_eq!(find(&v, "people", P1)["relationship"], "big sister");
    assert_eq!(v["rev"], 3);
    let mut d = person(P1, "Kate");
    d["deleted_at"] = json!(5);
    let v = push(&state, json!({"since": 3, "people": [d]})).await;
    assert!(find(&v, "people", P1)["deleted_at"].is_number());
    assert!(find(&v, "gift_ideas", G1)["deleted_at"].is_number());
    assert!(people::live_people(&pool).await.unwrap().is_empty());
}

#[tokio::test]
async fn push_person_name_clash_merges_and_repoints_gift() {
    let (pool, state) = setup().await;
    let kate = add(&pool, "Kate").await;
    let mut p = person(P1, "kate");
    p["relationship"] = json!("sister");
    let mut f = fact(F1, "kate_shoe_size", "6");
    f["person_id"] = json!(P1);
    let v = push(
        &state,
        json!({"since": kate.rev, "people": [p], "gift_ideas": [gift(G1, P1, "scarf")], "facts": [f]}),
    )
    .await;
    let canon = find(&v, "people", &kate.id);
    assert_eq!(canon["relationship"], "sister");
    assert!(canon["deleted_at"].is_null());
    assert!(find(&v, "people", P1)["deleted_at"].is_number());
    assert_eq!(find(&v, "gift_ideas", G1)["person_id"], kate.id.as_str());
    assert_eq!(find(&v, "facts", F1)["person_id"], kate.id.as_str());
    let live = people::live_people(&pool).await.unwrap();
    assert_eq!(live.len(), 1);
    assert_eq!(live[0].id, kate.id);
    assert_eq!(
        people::gift_ideas(&pool, &kate.id, true)
            .await
            .unwrap()
            .len(),
        1
    );
}

#[tokio::test]
async fn push_fact_key_clash_updates_existing_with_history() {
    let (pool, state) = setup().await;
    let old = put_fact(&pool, "car_reg", "AB12 CDE").await;
    let mut f = fact(F1, "Car reg", "XY34 ZZZ");
    f["source"] = json!("extracted");
    let v = push(&state, json!({"since": old.rev, "facts": [f]})).await;
    let canon = find(&v, "facts", &old.id);
    assert_eq!(canon["value"], "XY34 ZZZ");
    assert_eq!(canon["source"], "extracted");
    assert!(canon["deleted_at"].is_null());
    assert!(find(&v, "facts", F1)["deleted_at"].is_number());
    assert_eq!(history(&pool, "car_reg").await, vec!["AB12 CDE"]);
    let live = facts::live_facts(&pool).await.unwrap();
    assert_eq!(live.len(), 1);
    assert_eq!(live[0].id, old.id);
}

#[tokio::test]
async fn push_fact_edit_writes_history() {
    let (pool, state) = setup().await;
    let v = push(
        &state,
        json!({"since": 0, "facts": [fact(F1, "car_reg", "AB12 CDE")]}),
    )
    .await;
    assert_eq!(find(&v, "facts", F1)["key"], "car_reg");
    let mut e = fact(F1, "car_reg", "XY34 ZZZ");
    e["pinned"] = json!(true);
    let v = push(&state, json!({"since": 1, "facts": [e]})).await;
    let got = find(&v, "facts", F1);
    assert_eq!(got["value"], "XY34 ZZZ");
    assert_eq!(got["pinned"], true);
    assert_eq!(got["rev"], 2);
    assert_eq!(history(&pool, "car_reg").await, vec!["AB12 CDE"]);
    // pin-only change: new rev, no extra history
    let mut u = fact(F1, "car_reg", "XY34 ZZZ");
    u["pinned"] = json!(false);
    let v = push(&state, json!({"since": 2, "facts": [u]})).await;
    assert_eq!(find(&v, "facts", F1)["pinned"], false);
    assert_eq!(history(&pool, "car_reg").await.len(), 1);
}

#[tokio::test]
async fn push_gift_for_deleted_person_ignored() {
    let (pool, state) = setup().await;
    let kate = add(&pool, "Kate").await;
    people::delete_person(&pool, &kate.id).await.unwrap();
    let since = get(&state, 0).await["rev"].as_i64().unwrap();
    let v = push(
        &state,
        json!({"since": since, "gift_ideas": [
            gift(G1, &kate.id, "scarf"),
            gift(G2, "0190a000-0000-7000-8000-0000000000ff", "book"),
        ]}),
    )
    .await;
    assert!(arr(&v, "gift_ideas").is_empty());
    assert_eq!(v["rev"], since);
    // a fact for an unknown person is kept without the link
    let mut f = fact(F2, "x", "y");
    f["person_id"] = json!("0190a000-0000-7000-8000-0000000000ff");
    let v = push(&state, json!({"since": since, "facts": [f]})).await;
    assert_eq!(find(&v, "facts", F2)["person_id"], Value::Null);
}

#[tokio::test]
async fn replay_idempotent_all_entities() {
    let (pool, state) = setup().await;
    let kate = add(&pool, "Kate").await;
    put_fact(&pool, "car_reg", "AB12 CDE").await;
    let l = match store::create_list(&pool, "Todo").await.unwrap() {
        CreateOutcome::Created(l) | CreateOutcome::Exists(l) => l,
    };
    let item = json!({
        "id": I1, "list_id": l.id, "text": "milk", "done": false,
        "due_date": null, "notes": null, "position": 1.0, "deleted_at": null
    });
    let body = |since: i64| {
        json!({
            "since": since,
            "items": [item.clone()],
            "people": [person(P1, "Kate"), person(P2, "Tom")],
            "gift_ideas": [gift(G1, P1, "scarf"), gift(G2, P2, "book")],
            "facts": [fact(F1, "car_reg", "XY34 ZZZ"), fact(F2, "tom_shoe_size", "10")],
        })
    };
    let first = push(&state, body(0)).await;
    let rev1 = first["rev"].as_i64().unwrap();
    assert_eq!(
        find(&first, "gift_ideas", G1)["person_id"],
        kate.id.as_str()
    );
    let second = push(&state, body(rev1)).await;
    for k in ["items", "people", "gift_ideas", "facts", "lists"] {
        assert!(
            arr(&second, k).is_empty(),
            "{k} changed on replay: {second}"
        );
    }
    assert_eq!(second["rev"], rev1);
    assert_eq!(history(&pool, "car_reg").await, vec!["AB12 CDE"]);
}

#[tokio::test]
async fn m2_push_without_new_fields_still_works() {
    let (pool, state) = setup().await;
    let l = match store::create_list(&pool, "Todo").await.unwrap() {
        CreateOutcome::Created(l) | CreateOutcome::Exists(l) => l,
    };
    let v = push(
        &state,
        json!({"since": 0, "items": [{
            "id": I1, "list_id": l.id, "text": "milk", "done": false,
            "due_date": null, "notes": null, "position": 1.0, "deleted_at": null
        }]}),
    )
    .await;
    assert_eq!(arr(&v, "items").len(), 1);
    assert!(arr(&v, "people").is_empty());
    let v = push(&state, json!({"since": 0})).await;
    assert_eq!(arr(&v, "lists").len(), 1);
}

#[tokio::test]
async fn push_validation_rejects_bad_new_entities() {
    let (_pool, state) = setup().await;
    let bad_birthday = {
        let mut p = person(P1, "Kate");
        p["birthday_month"] = json!(2);
        p["birthday_day"] = json!(30);
        p
    };
    let day_only = {
        let mut p = person(P1, "Kate");
        p["birthday_day"] = json!(3);
        p
    };
    let bad_source = {
        let mut f = fact(F1, "k", "v");
        f["source"] = json!("guessed");
        f
    };
    for body in [
        json!({"since": 0, "people": [person("nope", "Kate")]}),
        json!({"since": 0, "people": [person(P1, "  ")]}),
        json!({"since": 0, "people": [bad_birthday]}),
        json!({"since": 0, "people": [day_only]}),
        json!({"since": 0, "gift_ideas": [gift(G1, P1, " ")]}),
        json!({"since": 0, "facts": [fact(F1, "k", " ")]}),
        json!({"since": 0, "facts": [fact(F1, "!!!", "v")]}),
        json!({"since": 0, "facts": [bad_source]}),
    ] {
        // A valid fact alongside: the whole push is rejected, not just the bad row.
        let mut b = body.clone();
        b["facts"] = match b["facts"].take() {
            Value::Array(mut a) => {
                a.push(fact(F2, "ok", "fine"));
                Value::Array(a)
            }
            _ => json!([fact(F2, "ok", "fine")]),
        };
        let (s, _) = push_raw(&state, b).await;
        assert_eq!(s, StatusCode::BAD_REQUEST, "{body}");
    }
    let v = get(&state, 0).await;
    assert!(arr(&v, "people").is_empty() && arr(&v, "facts").is_empty());
}

#[tokio::test]
async fn push_fact_unlink_and_delete() {
    let (pool, state) = setup().await;
    let kate = add(&pool, "Kate").await;
    let mut f = fact(F1, "kate_shoe_size", "6");
    f["person_id"] = json!(kate.id);
    let v = push(&state, json!({"since": 0, "facts": [f]})).await;
    assert_eq!(find(&v, "facts", F1)["person_id"], kate.id.as_str());
    let since = v["rev"].as_i64().unwrap();
    let v = push(
        &state,
        json!({"since": since, "facts": [fact(F1, "kate_shoe_size", "6")]}),
    )
    .await;
    assert_eq!(find(&v, "facts", F1)["person_id"], Value::Null);
    let since = v["rev"].as_i64().unwrap();
    let mut d = fact(F1, "kate_shoe_size", "6");
    d["deleted_at"] = json!(1);
    let v = push(&state, json!({"since": since, "facts": [d.clone()]})).await;
    assert!(find(&v, "facts", F1)["deleted_at"].is_number());
    assert!(facts::live_facts(&pool).await.unwrap().is_empty());
    let since = v["rev"].as_i64().unwrap();
    let v = push(&state, json!({"since": since, "facts": [d]})).await;
    assert!(arr(&v, "facts").is_empty());
}

#[tokio::test]
async fn ignored_person_rename_clash_returns_server_row() {
    let (pool, state) = setup().await;
    add(&pool, "Kate").await;
    let tom = add(&pool, "Tom").await;
    let v = push(
        &state,
        json!({"since": tom.rev, "people": [person(&tom.id, "KATE")]}),
    )
    .await;
    let got = find(&v, "people", &tom.id);
    assert_eq!(got["name"], "Tom");
    assert!(got["rev"].as_i64().unwrap() > tom.rev);
    assert_eq!(arr(&v, "people").len(), 1);
    let live = people::live_people(&pool).await.unwrap();
    assert_eq!(
        live.iter().map(|p| p.name.as_str()).collect::<Vec<_>>(),
        ["Kate", "Tom"]
    );
}

#[tokio::test]
async fn ignored_fact_key_clash_returns_server_row() {
    let (pool, state) = setup().await;
    let v = push(
        &state,
        json!({"since": 0, "facts": [fact(F1, "car_reg", "AB12 CDE")]}),
    )
    .await;
    put_fact(&pool, "wifi", "hunter2").await;
    let since = get(&state, 0).await["rev"].as_i64().unwrap();
    assert!(since > v["rev"].as_i64().unwrap());
    let v = push(
        &state,
        json!({"since": since, "facts": [fact(F1, "wifi", "x")]}),
    )
    .await;
    let got = find(&v, "facts", F1);
    assert_eq!(got["key"], "car_reg");
    assert_eq!(got["value"], "AB12 CDE");
    assert_eq!(arr(&v, "facts").len(), 1);
    assert_eq!(history(&pool, "wifi").await.len(), 0);
}

/// Pushes a new "Kate" with id P1 while a live Kate exists; returns (kate id, rev after).
async fn merge_kate(pool: &SqlitePool, state: &AppState) -> (String, i64) {
    let kate = add(pool, "Kate").await;
    let v = push(
        state,
        json!({"since": kate.rev, "people": [person(P1, "Kate")]}),
    )
    .await;
    let tomb = find(&v, "people", P1);
    assert!(tomb["deleted_at"].is_number());
    assert_eq!(tomb["merged_into"], kate.id.as_str());
    assert_eq!(
        find(&get(state, 0).await, "people", &kate.id)["merged_into"],
        Value::Null
    );
    (kate.id, v["rev"].as_i64().unwrap())
}

#[tokio::test]
async fn later_push_gift_for_merged_person_follows_redirect() {
    let (pool, state) = setup().await;
    let (kate, since) = merge_kate(&pool, &state).await;
    let v = push(
        &state,
        json!({"since": since, "gift_ideas": [gift(G1, P1, "scarf")]}),
    )
    .await;
    assert_eq!(find(&v, "gift_ideas", G1)["person_id"], kate.as_str());
    assert_eq!(
        people::gift_ideas(&pool, &kate, true).await.unwrap().len(),
        1
    );
}

#[tokio::test]
async fn later_push_fact_link_to_merged_person_follows_redirect() {
    let (pool, state) = setup().await;
    let (kate, since) = merge_kate(&pool, &state).await;
    let mut f = fact(F1, "kate_shoe_size", "6");
    f["person_id"] = json!(P1);
    let v = push(&state, json!({"since": since, "facts": [f]})).await;
    assert_eq!(find(&v, "facts", F1)["person_id"], kate.as_str());
}

#[tokio::test]
async fn later_edit_of_merged_fact_applies_to_canonical() {
    let (pool, state) = setup().await;
    let old = put_fact(&pool, "car_reg", "AB12 CDE").await;
    let v = push(
        &state,
        json!({"since": old.rev, "facts": [fact(F1, "car_reg", "XY34 ZZZ")]}),
    )
    .await;
    assert_eq!(find(&v, "facts", F1)["merged_into"], old.id.as_str());
    assert_eq!(find(&v, "facts", &old.id)["merged_into"], Value::Null);
    let since = v["rev"].as_i64().unwrap();
    let mut e = fact(F1, "car_reg", "CD56 EFG");
    e["pinned"] = json!(true);
    let v = push(&state, json!({"since": since, "facts": [e]})).await;
    let canon = find(&v, "facts", &old.id);
    assert_eq!(canon["value"], "CD56 EFG");
    // A redirected edit keeps the canonical's pin whatever the phone pushes.
    assert_eq!(canon["pinned"], false);
    assert_eq!(arr(&v, "facts").len(), 1);
    assert_eq!(
        history(&pool, "car_reg").await,
        vec!["XY34 ZZZ", "AB12 CDE"]
    );
    let live = facts::live_facts(&pool).await.unwrap();
    assert_eq!(live.len(), 1);
    assert_eq!(live[0].id, old.id);
}

#[tokio::test]
async fn new_fact_key_clash_keeps_canonical_pin() {
    let (pool, state) = setup().await;
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await.unwrap();
    let old = match facts::upsert_fact(&mut tx, "car_reg", "AB12 CDE", None, "said", Some(true))
        .await
        .unwrap()
    {
        UpsertOutcome::Created(f) => f,
        o => panic!("expected created, got {o:?}"),
    };
    tx.commit().await.unwrap();
    // A new row for a key the phone had not cached, unpinned, merges into the pinned fact.
    let v = push(
        &state,
        json!({"since": old.rev, "facts": [fact(F1, "car_reg", "XY34 ZZZ")]}),
    )
    .await;
    assert_eq!(find(&v, "facts", F1)["merged_into"], old.id.as_str());
    let canon = find(&v, "facts", &old.id);
    assert_eq!(canon["value"], "XY34 ZZZ");
    assert_eq!(canon["pinned"], true);
    assert_eq!(history(&pool, "car_reg").await, vec!["AB12 CDE"]);
    let live = facts::live_facts(&pool).await.unwrap();
    assert_eq!(live.len(), 1);
    assert!(live[0].pinned);
}

#[tokio::test]
async fn redirected_fact_edit_keeps_canonical_link_and_pin() {
    let (pool, state) = setup().await;
    let kate = add(&pool, "Kate").await;
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await.unwrap();
    let old = match facts::upsert_fact(
        &mut tx,
        "kate_shoe_size",
        "5",
        Some(&kate.id),
        "said",
        Some(true),
    )
    .await
    .unwrap()
    {
        UpsertOutcome::Created(f) => f,
        o => panic!("expected created, got {o:?}"),
    };
    tx.commit().await.unwrap();
    // The phone pushes a new, unlinked and unpinned row for the same key: it merges.
    let v = push(
        &state,
        json!({"since": old.rev, "facts": [fact(F1, "kate_shoe_size", "6")]}),
    )
    .await;
    assert_eq!(find(&v, "facts", F1)["merged_into"], old.id.as_str());
    let since = v["rev"].as_i64().unwrap();
    // The phone still holds the merged id, unlinked and unpinned, and edits its value.
    let v = push(
        &state,
        json!({"since": since, "facts": [fact(F1, "kate_shoe_size", "7")]}),
    )
    .await;
    let canon = find(&v, "facts", &old.id);
    assert_eq!(canon["value"], "7");
    assert_eq!(canon["person_id"], kate.id.as_str());
    assert_eq!(canon["pinned"], true);
    assert_eq!(history(&pool, "kate_shoe_size").await, vec!["6", "5"]);
    let live = facts::live_facts(&pool).await.unwrap();
    assert_eq!(live.len(), 1);
    assert_eq!(live[0].person_id.as_deref(), Some(kate.id.as_str()));
    assert!(live[0].pinned);
}

#[tokio::test]
async fn delete_of_merged_fact_deletes_canonical() {
    let (pool, state) = setup().await;
    let old = put_fact(&pool, "car_reg", "AB12 CDE").await;
    let v = push(
        &state,
        json!({"since": old.rev, "facts": [fact(F1, "car_reg", "XY34 ZZZ")]}),
    )
    .await;
    let since = v["rev"].as_i64().unwrap();
    let mut d = fact(F1, "car_reg", "XY34 ZZZ");
    d["deleted_at"] = json!(1);
    let v = push(&state, json!({"since": since, "facts": [d.clone()]})).await;
    assert!(find(&v, "facts", &old.id)["deleted_at"].is_number());
    assert!(facts::live_facts(&pool).await.unwrap().is_empty());
    let since = v["rev"].as_i64().unwrap();
    let v = push(&state, json!({"since": since, "facts": [d]})).await;
    assert!(arr(&v, "facts").is_empty());
    assert_eq!(v["rev"], since);
}

#[tokio::test]
async fn delete_of_merged_person_deletes_canonical() {
    let (pool, state) = setup().await;
    let (kate, since) = merge_kate(&pool, &state).await;
    people::add_gift_idea(&pool, &kate, "scarf", None)
        .await
        .unwrap();
    let mut f = fact(F1, "kate_shoe_size", "6");
    f["person_id"] = json!(kate);
    push(&state, json!({"since": since, "facts": [f]})).await;
    let since = get(&state, 0).await["rev"].as_i64().unwrap();
    let mut d = person(P1, "Kate");
    d["deleted_at"] = json!(1);
    let v = push(&state, json!({"since": since, "people": [d.clone()]})).await;
    assert!(find(&v, "people", &kate)["deleted_at"].is_number());
    assert!(arr(&v, "gift_ideas")[0]["deleted_at"].is_number());
    assert_eq!(find(&v, "facts", F1)["person_id"], Value::Null);
    assert!(people::live_people(&pool).await.unwrap().is_empty());
    let since = v["rev"].as_i64().unwrap();
    let v = push(&state, json!({"since": since, "people": [d]})).await;
    assert!(arr(&v, "people").is_empty());
    assert_eq!(v["rev"], since);
}

#[tokio::test]
async fn later_edit_of_merged_person_applies_to_canonical() {
    let (pool, state) = setup().await;
    let (kate, since) = merge_kate(&pool, &state).await;
    add(&pool, "Tom").await;
    let since = get(&state, since).await["rev"].as_i64().unwrap();
    // an edit made on the phone before it learned of the merge
    let mut e = person(P1, "Kate");
    e["relationship"] = json!("sister");
    e["birthday_month"] = json!(3);
    e["birthday_day"] = json!(14);
    let v = push(&state, json!({"since": since, "people": [e.clone()]})).await;
    let canon = find(&v, "people", &kate);
    assert_eq!(canon["relationship"], "sister");
    assert_eq!(canon["birthday_day"], 14);
    assert_eq!(canon["name"], "Kate");
    assert!(find(&get(&state, 0).await, "people", P1)["deleted_at"].is_number());
    // replay is a no-op
    let since = v["rev"].as_i64().unwrap();
    let v = push(&state, json!({"since": since, "people": [e]})).await;
    assert!(arr(&v, "people").is_empty());
    assert_eq!(v["rev"], since);
    // a rename via the merged id applies to the canonical person
    let v = push(
        &state,
        json!({"since": since, "people": [person(P1, "Katherine")]}),
    )
    .await;
    let canon = find(&v, "people", &kate);
    assert_eq!(canon["name"], "Katherine");
    assert_eq!(canon["relationship"], "sister");
    // a rename into a clash with a third person is ignored and re-sends the canonical row
    let since = v["rev"].as_i64().unwrap();
    let v = push(
        &state,
        json!({"since": since, "people": [person(P1, "TOM")]}),
    )
    .await;
    assert_eq!(arr(&v, "people").len(), 1);
    assert_eq!(find(&v, "people", &kate)["name"], "Katherine");
    let names: Vec<String> = people::live_people(&pool)
        .await
        .unwrap()
        .into_iter()
        .map(|p| p.name)
        .collect();
    assert_eq!(names, ["Katherine", "Tom"]);
}

#[tokio::test]
async fn extracted_push_with_same_value_keeps_said() {
    let (pool, state) = setup().await;
    // Alfred saved car_reg by tool ("said"); extraction raced the sync and re-found it.
    let said = put_fact(&pool, "car_reg", "XY34 ZZZ").await;
    let mut f = fact(F1, "car_reg", "XY34 ZZZ");
    f["source"] = json!("extracted");
    let v = push(&state, json!({"since": said.rev, "facts": [f]})).await;
    // The new row folds into the live fact, which keeps "said" and its rev.
    assert!(find(&v, "facts", F1)["deleted_at"].is_number());
    assert_eq!(find(&v, "facts", F1)["merged_into"], said.id.as_str());
    let live = facts::live_facts(&pool).await.unwrap();
    assert_eq!(live.len(), 1);
    assert_eq!(live[0].id, said.id);
    assert_eq!(live[0].source, "said");
    assert_eq!(live[0].rev, said.rev);
    assert!(history(&pool, "car_reg").await.is_empty());

    // Same id, pushed back as extracted with the same value: unchanged.
    let mut again = fact(&said.id, "car_reg", "XY34 ZZZ");
    again["source"] = json!("extracted");
    push(&state, json!({"since": 0, "facts": [again]})).await;
    let live = facts::live_facts(&pool).await.unwrap();
    assert_eq!(live[0].source, "said");
    assert_eq!(live[0].rev, said.rev);
}

#[tokio::test]
async fn delete_then_recreate_same_key_in_one_push_keeps_new_row() {
    let (pool, state) = setup().await;
    let old = put_fact(&pool, "car_reg", "AB12 CDE").await;
    let mut gone = fact(&old.id, "car_reg", "AB12 CDE");
    gone["deleted_at"] = json!(5);
    // The phone pushes tombstones first (SyncDao.dirtyFacts), so the delete lands first.
    push(
        &state,
        json!({"since": old.rev, "facts": [gone, fact(F1, "car_reg", "XY34 ZZZ")]}),
    )
    .await;
    let live = facts::live_facts(&pool).await.unwrap();
    assert_eq!(live.len(), 1);
    assert_eq!(live[0].id, F1);
    assert_eq!(live[0].value, "XY34 ZZZ");
}
