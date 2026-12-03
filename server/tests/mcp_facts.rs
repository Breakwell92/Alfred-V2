mod common;

use common::Client;
use serde_json::json;

#[tokio::test]
async fn remember_then_update_writes_history() {
    let mut c = Client::connect().await;
    assert_eq!(
        c.ok(
            "remember_fact",
            json!({"key": "Car Reg", "value": "AB12 CDE"})
        )
        .await,
        "I'll remember your car reg."
    );
    assert_eq!(
        c.ok(
            "remember_fact",
            json!({"key": "car_reg", "value": "XY34 ZZZ"})
        )
        .await,
        "Updated your car reg."
    );
    let text = c.ok("recall_fact", json!({"query": "car reg"})).await;
    assert!(
        text.starts_with("car_reg: XY34 ZZZ (was AB12 CDE until "),
        "{text}"
    );
}

#[tokio::test]
async fn history_capped_at_five() {
    let mut c = Client::connect().await;
    for i in 0..8 {
        c.ok(
            "remember_fact",
            json!({"key": "k", "value": format!("v{i}")}),
        )
        .await;
    }
    let text = c.ok("recall_fact", json!({"query": "k"})).await;
    assert_eq!(text.matches("was ").count(), 1, "{text}");
    assert!(text.starts_with("k: v7 (was v6 until "), "{text}");
}

#[tokio::test]
async fn same_value_is_unchanged_no_rev() {
    let mut c = Client::connect().await;
    c.ok("remember_fact", json!({"key": "car_reg", "value": "AB12"}))
        .await;
    let text = c
        .ok("remember_fact", json!({"key": "car_reg", "value": "AB12"}))
        .await;
    assert_eq!(text, "I already have your car reg as AB12.");
    let text = c.ok("recall_fact", json!({"query": "car_reg"})).await;
    assert_eq!(text, "car_reg: AB12");
}

#[tokio::test]
async fn recall_by_key_and_search() {
    let mut c = Client::connect().await;
    c.ok(
        "remember_fact",
        json!({"key": "car_reg", "value": "AB12 CDE"}),
    )
    .await;
    c.ok(
        "remember_fact",
        json!({"key": "home_address", "value": "1 High Street"}),
    )
    .await;
    assert_eq!(
        c.ok("recall_fact", json!({"query": "Car Reg"})).await,
        "car_reg: AB12 CDE"
    );
    assert_eq!(
        c.ok("recall_fact", json!({"query": "street"})).await,
        "home_address: 1 High Street"
    );
    assert_eq!(
        c.ok("recall_fact", json!({"query": "address"})).await,
        "home_address: 1 High Street"
    );
    assert_eq!(
        c.ok("recall_fact", json!({"query": "passport"})).await,
        "I don't have anything remembered about passport."
    );
}

#[tokio::test]
async fn recall_shows_history() {
    let mut c = Client::connect().await;
    c.ok("remember_fact", json!({"key": "shoe_size", "value": "9"}))
        .await;
    c.ok("remember_fact", json!({"key": "shoe_size", "value": "10"}))
        .await;
    let text = c.ok("recall_fact", json!({"query": "shoe size"})).await;
    let re_ok = text.starts_with("shoe_size: 10 (was 9 until ") && text.ends_with(")");
    assert!(re_ok, "{text}");
}

#[tokio::test]
async fn forget_tombstones_and_recall_misses() {
    let mut c = Client::connect().await;
    c.ok("remember_fact", json!({"key": "car_reg", "value": "AB12"}))
        .await;
    assert_eq!(
        c.ok("forget_fact", json!({"key": "Car Reg"})).await,
        "Forgotten your car reg."
    );
    let (text, err) = c.call("forget_fact", json!({"key": "car_reg"})).await;
    assert!(err, "got {text}");
    assert_eq!(text, "I don't have your car reg remembered.");
    assert_eq!(
        c.ok("recall_fact", json!({"query": "car_reg"})).await,
        "I don't have anything remembered about car_reg."
    );
    assert_eq!(
        c.ok("remember_fact", json!({"key": "car_reg", "value": "NEW1"}))
            .await,
        "I'll remember your car reg."
    );
}

#[tokio::test]
async fn list_facts_empty_reply() {
    let mut c = Client::connect().await;
    assert_eq!(
        c.ok("list_facts", json!({})).await,
        "I haven't remembered anything yet."
    );
    c.ok("remember_fact", json!({"key": "car_reg", "value": "A"}))
        .await;
    c.ok("remember_fact", json!({"key": "shoe size", "value": "9"}))
        .await;
    assert_eq!(c.ok("list_facts", json!({})).await, "car_reg, shoe_size");
}

#[tokio::test]
async fn remember_with_person_links() {
    let mut c = Client::connect().await;
    c.ok(
        "add_person",
        json!({"name": "Kate", "relationship": "sister"}),
    )
    .await;
    assert_eq!(
        c.ok(
            "remember_fact",
            json!({"key": "kate_shoe_size", "value": "6", "person": "my sister", "pinned": true})
        )
        .await,
        "I'll remember kate shoe size."
    );
    assert_eq!(
        c.ok(
            "remember_fact",
            json!({"key": "Kate's shoe size", "value": "7"})
        )
        .await,
        "Updated kate shoe size."
    );
    assert_eq!(
        c.ok("forget_fact", json!({"key": "kate shoe size"})).await,
        "Forgotten kate shoe size."
    );
    let (text, err) = c
        .call(
            "remember_fact",
            json!({"key": "x", "value": "y", "person": "Nobody"}),
        )
        .await;
    assert!(err, "{text}");
    let (text, err) = c
        .call("remember_fact", json!({"key": "!!!", "value": "y"}))
        .await;
    assert!(err);
    assert_eq!(text, "I need a name for that fact.");
}

#[tokio::test]
async fn remember_fact_description_guides_claude() {
    let mut c = Client::connect().await;
    let list = c.rpc("tools/list", json!({})).await;
    let tools = list["result"]["tools"].as_array().unwrap();
    let t = tools.iter().find(|t| t["name"] == "remember_fact").unwrap();
    let d = t["description"].as_str().unwrap();
    for needle in [
        "car_reg",
        "home_address",
        "kate_shoe_size",
        "pinned",
        "list_facts",
    ] {
        assert!(d.contains(needle), "missing {needle}: {d}");
    }
}
