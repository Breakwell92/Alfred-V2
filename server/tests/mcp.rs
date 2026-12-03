use std::sync::Arc;
use std::time::Duration;

use alfred_server::{AppState, app, open_memory_db};
use axum::Router;
use axum::body::Body;
use axum::http::{Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::{Value, json};
use tower::ServiceExt;

const TOKEN: &str = "0123456789abcdef0123456789abcdef";

/// A test MCP client: one router (so sessions persist across requests) plus the session id.
struct Client {
    router: Router,
    session: Option<String>,
    next_id: i64,
}

fn request(body: &Value, session: Option<&str>, token: Option<&str>) -> Request<Body> {
    // Real HTTP clients always send Host; rmcp rejects requests without one.
    let mut builder = Request::post("/mcp")
        .header("host", "127.0.0.1:8787")
        .header("content-type", "application/json")
        .header("accept", "application/json, text/event-stream");
    if let Some(t) = token {
        builder = builder.header("authorization", format!("Bearer {t}"));
    }
    if let Some(s) = session {
        builder = builder.header("mcp-session-id", s);
    }
    builder.body(Body::from(body.to_string())).unwrap()
}

/// Reads the response until a JSON-RPC message with the given id appears.
/// Handles both `application/json` and `text/event-stream` bodies.
async fn read_reply(res: axum::response::Response, id: i64) -> Value {
    let is_sse = res
        .headers()
        .get("content-type")
        .and_then(|v| v.to_str().ok())
        .is_some_and(|v| v.starts_with("text/event-stream"));
    let mut body = res.into_body();
    let mut buf = String::new();
    loop {
        let frame = tokio::time::timeout(Duration::from_secs(5), body.frame())
            .await
            .expect("timed out waiting for reply");
        let Some(frame) = frame else { break };
        if let Ok(data) = frame.unwrap().into_data() {
            buf.push_str(&String::from_utf8_lossy(&data));
        }
        if is_sse {
            for line in buf.lines() {
                if let Some(data) = line.strip_prefix("data:")
                    && let Ok(v) = serde_json::from_str::<Value>(data.trim())
                    && v["id"] == json!(id)
                {
                    return v;
                }
            }
        }
    }
    if is_sse {
        panic!("no reply with id {id} in SSE body: {buf}");
    }
    serde_json::from_str(&buf).unwrap_or_else(|e| panic!("bad JSON body {buf:?}: {e}"))
}

impl Client {
    async fn connect() -> Self {
        let router = app(AppState {
            pool: open_memory_db().await.unwrap(),
            token: Arc::from(TOKEN),
            tz: chrono_tz::Europe::London,
            gmail: None,
        });
        let mut client = Client {
            router,
            session: None,
            next_id: 1,
        };
        let init = json!({
            "jsonrpc": "2.0", "id": 0, "method": "initialize",
            "params": {
                "protocolVersion": "2025-06-18",
                "capabilities": {},
                "clientInfo": {"name": "test", "version": "1.0"}
            }
        });
        let res = client
            .router
            .clone()
            .oneshot(request(&init, None, Some(TOKEN)))
            .await
            .unwrap();
        if res.status() != StatusCode::OK {
            let status = res.status();
            let body = res.into_body().collect().await.unwrap().to_bytes();
            panic!("initialize {status}: {}", String::from_utf8_lossy(&body));
        }
        client.session = res
            .headers()
            .get("mcp-session-id")
            .map(|v| v.to_str().unwrap().to_string());
        assert!(
            client.session.is_some(),
            "expected a stateful Mcp-Session-Id"
        );
        let reply = read_reply(res, 0).await;
        assert_eq!(reply["result"]["serverInfo"]["name"], "alfred");

        let note = json!({"jsonrpc": "2.0", "method": "notifications/initialized"});
        let res = client
            .router
            .clone()
            .oneshot(request(&note, client.session.as_deref(), Some(TOKEN)))
            .await
            .unwrap();
        assert!(res.status().is_success(), "initialized: {}", res.status());
        client
    }

    async fn rpc(&mut self, method: &str, params: Value) -> Value {
        let id = self.next_id;
        self.next_id += 1;
        let body = json!({"jsonrpc": "2.0", "id": id, "method": method, "params": params});
        let res = self
            .router
            .clone()
            .oneshot(request(&body, self.session.as_deref(), Some(TOKEN)))
            .await
            .unwrap();
        assert_eq!(res.status(), StatusCode::OK, "{method}");
        read_reply(res, id).await
    }

    /// Calls a tool; returns (text, is_error).
    async fn call(&mut self, name: &str, args: Value) -> (String, bool) {
        let reply = self
            .rpc("tools/call", json!({"name": name, "arguments": args}))
            .await;
        let result = &reply["result"];
        assert!(result.is_object(), "no result for {name}: {reply}");
        let text = result["content"][0]["text"]
            .as_str()
            .unwrap_or_default()
            .to_string();
        (text, result["isError"].as_bool().unwrap_or(false))
    }

    async fn ok(&mut self, name: &str, args: Value) -> String {
        let (text, is_error) = self.call(name, args).await;
        assert!(!is_error, "{name} errored: {text}");
        text
    }
}

#[tokio::test]
async fn tools_list_has_all_tools_and_no_forbidden_keywords() {
    let mut c = Client::connect().await;
    let reply = c.rpc("tools/list", json!({})).await;
    let tools = reply["result"]["tools"].as_array().unwrap();
    let mut names: Vec<&str> = tools.iter().map(|t| t["name"].as_str().unwrap()).collect();
    names.sort();
    assert_eq!(
        names,
        [
            "add_gift_idea",
            "add_item",
            "add_person",
            "add_reminder",
            "cancel_reminder",
            "complete_item",
            "create_list",
            "find_person",
            "forget_fact",
            "list_emails",
            "list_facts",
            "list_gift_ideas",
            "list_items",
            "list_lists",
            "list_people",
            "list_reminders",
            "mark_gift_bought",
            "ping",
            "preview_email",
            "read_email",
            "recall_fact",
            "remember_fact",
            "remove_item",
            "reply_email",
            "send_email",
            "snooze_reminder",
            "upcoming_birthdays",
            "update_person"
        ]
    );
    for tool in tools {
        let schema = tool["inputSchema"].to_string();
        for bad in ["minimum", "maximum", "multipleOf", "minLength", "maxLength"] {
            assert!(
                !schema.contains(bad),
                "{} has {bad}: {schema}",
                tool["name"]
            );
        }
        let required: Vec<&str> = tool["inputSchema"]["required"]
            .as_array()
            .map(|r| r.iter().map(|v| v.as_str().unwrap()).collect())
            .unwrap_or_default();
        for optional in ["due_date", "notes", "include_done"] {
            assert!(
                !required.contains(&optional),
                "{} requires {optional}",
                tool["name"]
            );
        }
    }
}

#[tokio::test]
async fn ping_pongs() {
    let mut c = Client::connect().await;
    assert_eq!(c.ok("ping", json!({})).await, "pong");
}

#[tokio::test]
async fn add_then_list_items_round_trip() {
    let mut c = Client::connect().await;
    assert_eq!(
        c.ok("list_lists", json!({})).await,
        "You have no lists yet."
    );
    assert_eq!(
        c.ok("create_list", json!({"name": "Shopping list"})).await,
        "Created the Shopping list."
    );
    assert_eq!(
        c.ok("create_list", json!({"name": "shopping list"})).await,
        "You already have a list called Shopping list."
    );
    assert_eq!(
        c.ok("add_item", json!({"list": "shopping", "text": "milk"}))
            .await,
        "Added milk to Shopping list."
    );
    assert_eq!(
        c.ok(
            "add_item",
            json!({"list": "shopping", "text": "eggs", "due_date": "2025-12-05"})
        )
        .await,
        "Added eggs to Shopping list."
    );
    let text = c.ok("list_items", json!({"list": "shopping"})).await;
    assert!(text.contains("1. milk"), "{text}");
    assert_eq!(text, "Shopping list: 1. milk, 2. eggs (due Fri 5 Dec)");
    assert_eq!(c.ok("list_lists", json!({})).await, "Shopping list (2)");
}

#[tokio::test]
async fn bad_due_date_is_tool_error() {
    let mut c = Client::connect().await;
    c.ok("create_list", json!({"name": "Shopping"})).await;
    let (text, is_error) = c
        .call(
            "add_item",
            json!({"list": "Shopping", "text": "milk", "due_date": "Friday"}),
        )
        .await;
    assert!(is_error);
    assert_eq!(text, "due_date must be a date like 2026-12-05.");
}

#[tokio::test]
async fn add_item_unknown_list_names_existing() {
    let mut c = Client::connect().await;
    let (text, is_error) = c
        .call("add_item", json!({"list": "Garden", "text": "seeds"}))
        .await;
    assert!(is_error);
    assert_eq!(
        text,
        "There's no list called Garden, and you have no lists yet."
    );

    c.ok("create_list", json!({"name": "Shopping list"})).await;
    let (text, is_error) = c
        .call("add_item", json!({"list": "Garden", "text": "seeds"}))
        .await;
    assert!(is_error);
    assert!(text.contains("Your lists are: Shopping list"), "{text}");
    assert_eq!(
        text,
        "There's no list called Garden. Your lists are: Shopping list. Create one first?"
    );
}

#[tokio::test]
async fn complete_by_number_and_by_text() {
    let mut c = Client::connect().await;
    c.ok("create_list", json!({"name": "Shopping"})).await;
    for item in ["milk", "eggs", "bread"] {
        c.ok("add_item", json!({"list": "Shopping", "text": item}))
            .await;
    }
    assert_eq!(
        c.ok("complete_item", json!({"list": "Shopping", "item": "2"}))
            .await,
        "Ticked off eggs."
    );
    assert_eq!(
        c.ok("list_items", json!({"list": "Shopping"})).await,
        "Shopping: 1. milk, 2. bread"
    );
    assert_eq!(
        c.ok(
            "complete_item",
            json!({"list": "Shopping", "item": "Bread"})
        )
        .await,
        "Ticked off bread."
    );
    assert_eq!(
        c.ok("list_items", json!({"list": "Shopping"})).await,
        "Shopping: 1. milk"
    );
    let all = c
        .ok(
            "list_items",
            json!({"list": "Shopping", "include_done": true}),
        )
        .await;
    assert!(all.contains("eggs") && all.contains("bread"), "{all}");
    assert_eq!(
        c.ok("remove_item", json!({"list": "Shopping", "item": "1"}))
            .await,
        "Removed milk from Shopping."
    );
    assert_eq!(
        c.ok("list_items", json!({"list": "Shopping"})).await,
        "Shopping is empty."
    );
}

#[tokio::test]
async fn ambiguous_item_lists_candidates() {
    let mut c = Client::connect().await;
    shopping_with(&mut c, &["oat milk", "soy milk"]).await;
    let (text, is_error) = c
        .call("complete_item", json!({"list": "Shopping", "item": "milk"}))
        .await;
    assert!(is_error);
    assert_eq!(text, "Did you mean: oat milk, soy milk?");
    assert_eq!(
        c.ok(
            "complete_item",
            json!({"list": "Shopping", "item": "oat milk"})
        )
        .await,
        "Ticked off oat milk."
    );
    assert_eq!(
        c.ok("list_items", json!({"list": "Shopping"})).await,
        "Shopping: 1. soy milk"
    );
}

#[tokio::test]
async fn mcp_requires_token() {
    let router = app(AppState {
        pool: open_memory_db().await.unwrap(),
        token: Arc::from(TOKEN),
        tz: chrono_tz::Europe::London,
        gmail: None,
    });
    let init = json!({"jsonrpc": "2.0", "id": 0, "method": "initialize", "params": {}});
    let res = router.oneshot(request(&init, None, None)).await.unwrap();
    assert_eq!(res.status(), StatusCode::UNAUTHORIZED);
    assert!(
        res.into_body()
            .collect()
            .await
            .unwrap()
            .to_bytes()
            .is_empty()
    );
}

async fn shopping_with(c: &mut Client, items: &[&str]) {
    c.ok("create_list", json!({"name": "Shopping"})).await;
    for item in items {
        c.ok("add_item", json!({"list": "Shopping", "text": item}))
            .await;
    }
}

#[tokio::test]
async fn numbers_match_after_include_done_listing() {
    let mut c = Client::connect().await;
    shopping_with(&mut c, &["milk", "eggs", "bread"]).await;
    assert_eq!(
        c.ok("complete_item", json!({"list": "Shopping", "item": "1"}))
            .await,
        "Ticked off milk."
    );
    assert_eq!(
        c.ok(
            "list_items",
            json!({"list": "Shopping", "include_done": true})
        )
        .await,
        "Shopping: 1. eggs, 2. bread. Done: milk."
    );
    assert_eq!(
        c.ok("remove_item", json!({"list": "Shopping", "item": "2"}))
            .await,
        "Removed bread from Shopping."
    );
    assert_eq!(
        c.ok(
            "list_items",
            json!({"list": "Shopping", "include_done": true})
        )
        .await,
        "Shopping: 1. eggs. Done: milk."
    );
}

#[tokio::test]
async fn remove_done_item_by_text() {
    let mut c = Client::connect().await;
    shopping_with(&mut c, &["milk", "eggs"]).await;
    c.ok("complete_item", json!({"list": "Shopping", "item": "milk"}))
        .await;
    assert_eq!(
        c.ok("remove_item", json!({"list": "Shopping", "item": "milk"}))
            .await,
        "Removed milk from Shopping."
    );
    assert_eq!(
        c.ok(
            "list_items",
            json!({"list": "Shopping", "include_done": true})
        )
        .await,
        "Shopping: 1. eggs"
    );
}

#[tokio::test]
async fn remove_milk_prefers_exact_done_over_open_containment() {
    let mut c = Client::connect().await;
    shopping_with(&mut c, &["milk", "milk chocolate"]).await;
    c.ok("complete_item", json!({"list": "Shopping", "item": "1"}))
        .await;
    assert_eq!(
        c.ok("remove_item", json!({"list": "Shopping", "item": "milk"}))
            .await,
        "Removed milk from Shopping."
    );
    assert_eq!(
        c.ok(
            "list_items",
            json!({"list": "Shopping", "include_done": true})
        )
        .await,
        "Shopping: 1. milk chocolate"
    );
}

#[tokio::test]
async fn ham_does_not_match_shampoo_item() {
    let mut c = Client::connect().await;
    shopping_with(&mut c, &["shampoo"]).await;
    let (text, is_error) = c
        .call("remove_item", json!({"list": "Shopping", "item": "ham"}))
        .await;
    assert!(is_error, "{text}");
    assert_eq!(text, "There's no ham on Shopping.");
}

#[tokio::test]
async fn complete_already_done_says_so() {
    let mut c = Client::connect().await;
    shopping_with(&mut c, &["milk"]).await;
    c.ok("complete_item", json!({"list": "Shopping", "item": "milk"}))
        .await;
    assert_eq!(
        c.ok("complete_item", json!({"list": "Shopping", "item": "milk"}))
            .await,
        "milk is already ticked off."
    );
    assert_eq!(
        c.ok(
            "list_items",
            json!({"list": "Shopping", "include_done": true})
        )
        .await,
        "Shopping has nothing open. Done: milk."
    );
}

#[tokio::test]
async fn get_and_delete_mcp_with_session_but_no_token_are_401() {
    let c = Client::connect().await;
    let session = c.session.clone().unwrap();
    for method in ["GET", "DELETE"] {
        let req = Request::builder()
            .method(method)
            .uri("/mcp")
            .header("host", "127.0.0.1:8787")
            .header("accept", "text/event-stream")
            .header("mcp-session-id", &session)
            .body(Body::empty())
            .unwrap();
        let res = c.router.clone().oneshot(req).await.unwrap();
        assert_eq!(res.status(), StatusCode::UNAUTHORIZED, "{method}");
    }
}
