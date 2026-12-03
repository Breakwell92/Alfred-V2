#![allow(dead_code)]
use std::sync::Arc;
use std::time::Duration;

use alfred_server::{AppState, app, app_with_clock, open_memory_db};
use axum::Router;
use axum::body::Body;
use axum::http::{Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::{Value, json};
use sqlx::SqlitePool;
use tower::ServiceExt;

pub const TOKEN: &str = "0123456789abcdef0123456789abcdef";

/// A test MCP client: one router (so sessions persist across requests) plus the session id.
pub struct Client {
    router: Router,
    /// The same database the server uses, for arranging and checking state.
    pub pool: SqlitePool,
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
    pub async fn connect() -> Self {
        Self::connect_with_clock(None).await
    }

    /// A client whose server believes it is `now_ms` (epoch ms) for ever.
    pub async fn connect_at(now_ms: i64) -> Self {
        Self::connect_with_clock(Some(Arc::new(move || now_ms))).await
    }

    /// A client whose server is pinned to `now_ms` and talks to `gmail` instead of Google.
    pub async fn connect_with_gmail(
        now_ms: i64,
        gmail: Option<Arc<dyn alfred_server::gmail::GmailApi>>,
    ) -> Self {
        Self::connect_with(Some(Arc::new(move || now_ms)), gmail).await
    }

    async fn connect_with_clock(clock: Option<alfred_server::Clock>) -> Self {
        Self::connect_with(clock, None).await
    }

    async fn connect_with(
        clock: Option<alfred_server::Clock>,
        gmail: Option<Arc<dyn alfred_server::gmail::GmailApi>>,
    ) -> Self {
        let pool = open_memory_db().await.unwrap();
        let state = AppState {
            pool: pool.clone(),
            token: Arc::from(TOKEN),
            tz: chrono_tz::Europe::London,
            gmail,
        };
        let router = match clock {
            Some(clock) => app_with_clock(state, clock),
            None => app(state),
        };
        let mut client = Client {
            router,
            pool,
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

    pub async fn rpc(&mut self, method: &str, params: Value) -> Value {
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
    pub async fn call(&mut self, name: &str, args: Value) -> (String, bool) {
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

    pub async fn ok(&mut self, name: &str, args: Value) -> String {
        let (text, is_error) = self.call(name, args).await;
        assert!(!is_error, "{name} errored: {text}");
        text
    }
}
