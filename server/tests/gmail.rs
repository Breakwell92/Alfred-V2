use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};

use alfred_server::config::GoogleClient;
use alfred_server::gmail::{
    Email, GmailApi, HttpGmail, build_new, build_reply, default_query, plain_body, strip_html,
    trim_body,
};
use alfred_server::google::{GmailError, TokenSource};
use alfred_server::open_memory_db;
use axum::extract::{Path, Query, State};
use axum::http::{HeaderMap, StatusCode};
use axum::routing::{get, post};
use axum::{Json, Router};
use base64::Engine;
use base64::engine::general_purpose::{STANDARD, URL_SAFE, URL_SAFE_NO_PAD};
use serde_json::{Value, json};

fn now() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_millis() as i64
}

fn b64(s: &str) -> String {
    URL_SAFE_NO_PAD.encode(s)
}

fn text_part(mime: &str, text: &str) -> Value {
    json!({"mimeType": mime, "body": {"data": b64(text), "size": text.len()}})
}

#[test]
fn default_query_matches_spec() {
    assert_eq!(
        default_query(),
        "in:inbox category:primary is:unread newer_than:3d"
    );
}

#[test]
fn plain_part_preferred() {
    let payload = json!({
        "mimeType": "multipart/alternative",
        "parts": [text_part("text/html", "<p>html</p>"), text_part("text/plain", "plain words")],
    });
    assert_eq!(plain_body(&payload), "plain words");
}

#[test]
fn blank_plain_part_falls_back_to_html() {
    let payload = json!({
        "mimeType": "multipart/alternative",
        "parts": [text_part("text/plain", " \r\n \n"), text_part("text/html", "<p>real words</p>")],
    });
    assert_eq!(plain_body(&payload), "real words");
}

#[test]
fn padded_base64_is_accepted() {
    let payload = json!({"mimeType": "text/plain", "body": {"data": URL_SAFE.encode("ab")}});
    assert_eq!(plain_body(&payload), "ab");
}

#[test]
fn html_only_body_is_stripped_to_text() {
    let html = "<html><head><style>p{color:red}</style><script>alert('x')</script></head>\
        <body><p>Hello &amp; welcome</p><div>Line two<br>Line three</div>\
        <ul><li>one</li><li>a&nbsp;b &lt;c&gt; &quot;q&quot; it&#39;s</li></ul></body></html>";
    let payload = json!({"mimeType": "text/html", "body": {"data": b64(html)}});
    let text = plain_body(&payload);
    assert_eq!(
        text,
        "Hello & welcome\nLine two\nLine three\none\na b <c> \"q\" it's"
    );
    assert!(!text.contains("alert") && !text.contains("color"));
}

#[test]
fn strip_html_collapses_blank_runs_and_spaces() {
    assert_eq!(
        strip_html("<p>a</p><p></p><p></p><p></p><p>b   c</p>"),
        "a\n\nb c"
    );
}

#[test]
fn nested_multipart_found() {
    let payload = json!({
        "mimeType": "multipart/mixed",
        "parts": [
            {"mimeType": "multipart/related", "parts": [
                {"mimeType": "multipart/alternative", "parts": [
                    text_part("text/plain", "deep text"),
                    text_part("text/html", "<b>deep html</b>"),
                ]},
            ]},
            {"mimeType": "application/pdf", "filename": "a.pdf", "body": {"attachmentId": "x"}},
        ],
    });
    assert_eq!(plain_body(&payload), "deep text");
}

#[test]
fn body_trimmed_with_note() {
    let long = "word ".repeat(1000);
    let cut = trim_body(&long, 2000);
    assert!(cut.ends_with("\n(cut short)"));
    let kept = cut.strip_suffix("\n(cut short)").unwrap();
    assert!(kept.chars().count() <= 2000);
    assert!(kept.ends_with("word"), "cut at a word boundary: {kept:?}");
    assert_eq!(trim_body("short", 2000), "short");
}

#[test]
fn trim_never_splits_a_char() {
    let s = "é".repeat(3000);
    let cut = trim_body(&s, 2000);
    assert!(cut.starts_with('é') && cut.ends_with("(cut short)"));
    assert_eq!(cut.chars().filter(|c| *c == 'é').count(), 2000);
}

fn original() -> Email {
    Email {
        id: "m1".into(),
        thread_id: Some("t1".into()),
        message_id_header: "<orig@mail.example>".into(),
        references: "<older@mail.example>".into(),
        from: "Sam Lee".into(),
        from_address: "sam@example.com".into(),
        to: "dan@example.com".into(),
        subject: "Lunch".into(),
        date_ms: 1,
        body: "hi".into(),
    }
}

/// Splits a built message into (headers, decoded body).
fn parse(raw: &str) -> (Vec<(String, String)>, String) {
    let (head, body) = raw
        .split_once("\r\n\r\n")
        .expect("blank line after headers");
    assert!(
        !head.replace("\r\n", "").contains('\n'),
        "bare LF in headers"
    );
    let headers = head
        .split("\r\n")
        .map(|l| {
            let (k, v) = l.split_once(": ").unwrap();
            (k.to_string(), v.to_string())
        })
        .collect();
    let decoded = STANDARD.decode(body.replace("\r\n", "")).unwrap();
    (headers, String::from_utf8(decoded).unwrap())
}

fn header<'a>(h: &'a [(String, String)], name: &str) -> &'a str {
    h.iter()
        .find(|(k, _)| k == name)
        .map(|(_, v)| v.as_str())
        .unwrap_or_else(|| panic!("no {name}"))
}

#[test]
fn reply_threads_and_prefixes_subject() {
    let raw = build_reply(&original(), "dan@example.com", "Sounds good\nSee you");
    let (h, body) = parse(&raw);
    assert_eq!(header(&h, "From"), "dan@example.com");
    assert_eq!(header(&h, "To"), "sam@example.com");
    assert_eq!(header(&h, "Subject"), "Re: Lunch");
    assert_eq!(header(&h, "In-Reply-To"), "<orig@mail.example>");
    assert_eq!(
        header(&h, "References"),
        "<older@mail.example> <orig@mail.example>"
    );
    assert_eq!(header(&h, "MIME-Version"), "1.0");
    assert_eq!(header(&h, "Content-Type"), "text/plain; charset=UTF-8");
    assert_eq!(body, "Sounds good\r\nSee you");
}

#[test]
fn reply_without_prior_references() {
    let mut e = original();
    e.references = String::new();
    let (h, _) = parse(&build_reply(&e, "dan@example.com", "x"));
    assert_eq!(header(&h, "References"), "<orig@mail.example>");
}

#[test]
fn reply_keeps_existing_re() {
    for subject in ["Re: Lunch", "RE: Lunch", "re: Lunch"] {
        let mut e = original();
        e.subject = subject.into();
        let (h, _) = parse(&build_reply(&e, "dan@example.com", "x"));
        assert_eq!(header(&h, "Subject"), subject);
    }
}

#[test]
fn new_message_headers() {
    let raw = build_new("dan@example.com", "sam@example.com", "Hello", "Body text");
    let (h, body) = parse(&raw);
    assert_eq!(header(&h, "From"), "dan@example.com");
    assert_eq!(header(&h, "To"), "sam@example.com");
    assert_eq!(header(&h, "Subject"), "Hello");
    assert!(h.iter().all(|(k, _)| k != "In-Reply-To"));
    assert_eq!(body, "Body text");
}

#[test]
fn non_ascii_subject_and_body_are_encoded() {
    let raw = build_new(
        "dan@example.com",
        "sam@example.com",
        "Café ☕ 日本語",
        "naïve ☕",
    );
    assert!(raw.is_ascii());
    let (h, body) = parse(&raw);
    let subject = header(&h, "Subject");
    let words: Vec<&str> = subject.split("\r\n ").collect();
    let mut decoded = String::new();
    for w in words {
        let inner = w
            .strip_prefix("=?UTF-8?B?")
            .unwrap()
            .strip_suffix("?=")
            .unwrap();
        decoded.push_str(&String::from_utf8(STANDARD.decode(inner).unwrap()).unwrap());
    }
    assert_eq!(decoded, "Café ☕ 日本語");
    assert_eq!(body, "naïve ☕");
}

#[test]
fn header_injection_is_blocked() {
    let raw = build_new(
        "dan@example.com",
        "sam@example.com\r\nBcc: evil@example.com",
        "Hi\r\nBcc: evil@example.com",
        "body",
    );
    let (h, _) = parse(&raw);
    assert!(h.iter().all(|(k, _)| k != "Bcc"));
    assert!(!raw.contains("\nBcc:"));
    let mut e = original();
    e.from_address = "sam@example.com\nBcc: evil@example.com".into();
    e.subject = "x\r\nBcc: evil@example.com".into();
    e.message_id_header = "<a@b>\r\nBcc: evil@example.com".into();
    let (h, _) = parse(&build_reply(&e, "dan@example.com", "x"));
    assert!(h.iter().all(|(k, _)| k != "Bcc"));
}

// ---- HttpGmail against a local stub ----

#[derive(Clone, Default)]
struct Stub {
    /// Authorization headers seen on gmail endpoints.
    seen_auth: Arc<Mutex<Vec<String>>>,
    queries: Arc<Mutex<Vec<std::collections::HashMap<String, String>>>>,
    sent: Arc<Mutex<Vec<Value>>>,
    token_calls: Arc<AtomicUsize>,
    /// Gmail answers 401 to this bearer token.
    reject: Option<&'static str>,
    fail_500: bool,
}

fn auth_of(h: &HeaderMap) -> String {
    h.get("authorization")
        .and_then(|v| v.to_str().ok())
        .unwrap_or_default()
        .to_string()
}

async fn token(State(s): State<Stub>) -> Json<Value> {
    let n = s.token_calls.fetch_add(1, Ordering::SeqCst) + 1;
    Json(json!({"access_token": format!("tok-{n}"), "expires_in": 3600, "token_type": "Bearer"}))
}

fn guard(s: &Stub, h: &HeaderMap) -> Option<(StatusCode, Json<Value>)> {
    let a = auth_of(h);
    s.seen_auth.lock().unwrap().push(a.clone());
    if s.fail_500 {
        return Some((
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({"error": "SECRET BODY"})),
        ));
    }
    if Some(a.trim_start_matches("Bearer ")) == s.reject {
        return Some((StatusCode::UNAUTHORIZED, Json(json!({}))));
    }
    None
}

async fn profile(State(s): State<Stub>, h: HeaderMap) -> (StatusCode, Json<Value>) {
    if let Some(r) = guard(&s, &h) {
        return r;
    }
    (
        StatusCode::OK,
        Json(json!({"emailAddress": "dan@example.com"})),
    )
}

async fn list(
    State(s): State<Stub>,
    h: HeaderMap,
    Query(q): Query<std::collections::HashMap<String, String>>,
) -> (StatusCode, Json<Value>) {
    if let Some(r) = guard(&s, &h) {
        return r;
    }
    s.queries.lock().unwrap().push(q);
    (
        StatusCode::OK,
        Json(json!({"messages": [{"id": "m1", "threadId": "t1"}, {"id": "m2", "threadId": "t2"}]})),
    )
}

async fn message(
    State(s): State<Stub>,
    h: HeaderMap,
    Path(id): Path<String>,
    Query(q): Query<std::collections::HashMap<String, String>>,
) -> (StatusCode, Json<Value>) {
    if let Some(r) = guard(&s, &h) {
        return r;
    }
    s.queries.lock().unwrap().push(q.clone());
    let headers = |from: &str| {
        json!([
            {"name": "From", "value": from},
            {"name": "To", "value": "Dan <dan@example.com>"},
            {"name": "Subject", "value": "Lunch?"},
            {"name": "Message-ID", "value": "<orig@mail.example>"},
            {"name": "References", "value": "<older@mail.example>"},
            {"name": "Date", "value": "Mon, 1 Dec 2026 10:00:00 +0000"},
        ])
    };
    match id.as_str() {
        "m1" if q.get("format").map(String::as_str) == Some("full") => (
            StatusCode::OK,
            Json(json!({
                "id": "m1", "threadId": "t1", "internalDate": "1790000000000", "snippet": "snip",
                "payload": {"mimeType": "text/plain", "headers": headers("\"Lee, Sam\" <sam@example.com>"),
                            "body": {"data": b64("full body")}},
            })),
        ),
        "m3" => (
            StatusCode::OK,
            Json(json!({
                "id": "m3", "threadId": "", "internalDate": "1790000000000",
                "payload": {"mimeType": "text/plain", "headers": headers("sam@example.com"),
                            "body": {"data": b64("x")}},
            })),
        ),
        "m1" => (
            StatusCode::OK,
            Json(
                json!({"id": "m1", "internalDate": "1790000000000", "snippet": "snip one",
                        "payload": {"headers": headers("Sam Lee <sam@example.com>")}}),
            ),
        ),
        "m2" => (
            StatusCode::OK,
            Json(
                json!({"id": "m2", "internalDate": "1790000001000", "snippet": "snip two",
                        "payload": {"headers": headers("bare@example.com")}}),
            ),
        ),
        _ => (StatusCode::NOT_FOUND, Json(json!({}))),
    }
}

async fn send(
    State(s): State<Stub>,
    h: HeaderMap,
    Json(b): Json<Value>,
) -> (StatusCode, Json<Value>) {
    if let Some(r) = guard(&s, &h) {
        return r;
    }
    s.sent.lock().unwrap().push(b);
    (StatusCode::OK, Json(json!({"id": "sent1"})))
}

async fn start(stub: Stub) -> HttpGmail {
    let router = Router::new()
        .route("/token", post(token))
        .route("/gmail/v1/users/me/profile", get(profile))
        .route("/gmail/v1/users/me/messages", get(list))
        .route("/gmail/v1/users/me/messages/send", post(send))
        .route("/gmail/v1/users/me/messages/{id}", get(message))
        .with_state(stub);
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let base = format!("http://{}", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, router).await.unwrap() });
    let pool = open_memory_db().await.unwrap();
    alfred_server::google::save_account(&pool, "dan@example.com", "refresh", 1)
        .await
        .unwrap();
    let tokens = TokenSource::with_endpoint(
        pool,
        GoogleClient {
            client_id: "id".into(),
            client_secret: "secret".into(),
        },
        format!("{base}/token"),
        Arc::new(now),
    );
    HttpGmail::with_base(tokens, base)
}

#[tokio::test]
async fn list_fetches_metadata_for_each_message() {
    let stub = Stub::default();
    let g = start(stub.clone()).await;
    let out = g.list("in:inbox", 5).await.unwrap();
    assert_eq!(out.len(), 2);
    assert_eq!(out[0].id, "m1");
    assert_eq!(out[0].from_name, "Sam Lee");
    assert_eq!(out[0].subject, "Lunch?");
    assert_eq!(out[0].date_ms, 1_790_000_000_000);
    assert_eq!(out[0].snippet, "snip one");
    assert_eq!(out[1].from_name, "bare@example.com");
    let qs = stub.queries.lock().unwrap();
    assert_eq!(qs[0]["q"], "in:inbox");
    assert_eq!(qs[0]["maxResults"], "5");
    assert_eq!(qs[1]["format"], "metadata");
}

#[tokio::test]
async fn get_parses_full_message() {
    let g = start(Stub::default()).await;
    let e = g.get("m1").await.unwrap();
    assert_eq!(e.thread_id.as_deref(), Some("t1"));
    assert_eq!(e.message_id_header, "<orig@mail.example>");
    assert_eq!(e.references, "<older@mail.example>");
    assert_eq!(e.from, "Lee, Sam");
    assert_eq!(e.from_address, "sam@example.com");
    assert_eq!(e.to, "Dan <dan@example.com>");
    assert_eq!(e.subject, "Lunch?");
    assert_eq!(e.date_ms, 1_790_000_000_000);
    assert_eq!(e.body, "full body");
}

#[tokio::test]
async fn empty_thread_id_is_none() {
    let g = start(Stub::default()).await;
    assert_eq!(g.get("m3").await.unwrap().thread_id, None);
}

#[tokio::test]
async fn get_missing_is_not_found() {
    let g = start(Stub::default()).await;
    assert_eq!(g.get("nope").await.unwrap_err(), GmailError::NotFound);
}

#[tokio::test]
async fn my_address_comes_from_profile() {
    let g = start(Stub::default()).await;
    assert_eq!(g.my_address().await.unwrap(), "dan@example.com");
}

#[tokio::test]
async fn send_posts_base64url_raw_with_thread() {
    let stub = Stub::default();
    let g = start(stub.clone()).await;
    let raw = build_new("dan@example.com", "sam@example.com", "Hi", "ünï");
    g.send(raw.clone(), Some("t1".into())).await.unwrap();
    g.send(raw.clone(), None).await.unwrap();
    let sent = stub.sent.lock().unwrap();
    assert_eq!(sent[0]["threadId"], "t1");
    let decoded = URL_SAFE_NO_PAD
        .decode(sent[0]["raw"].as_str().unwrap())
        .unwrap();
    assert_eq!(String::from_utf8(decoded).unwrap(), raw);
    assert!(sent[1].get("threadId").is_none());
}

#[tokio::test]
async fn unauthorized_forgets_token_and_retries_once() {
    let stub = Stub {
        reject: Some("tok-1"),
        ..Stub::default()
    };
    let g = start(stub.clone()).await;
    assert_eq!(g.my_address().await.unwrap(), "dan@example.com");
    assert_eq!(stub.token_calls.load(Ordering::SeqCst), 2);
    assert_eq!(
        *stub.seen_auth.lock().unwrap(),
        vec!["Bearer tok-1", "Bearer tok-2"]
    );
}

#[tokio::test]
async fn refreshed_token_is_reused_afterwards() {
    let stub = Stub {
        reject: Some("tok-1"),
        ..Stub::default()
    };
    let g = start(stub.clone()).await;
    g.my_address().await.unwrap();
    // second call reuses tok-2 without another refresh
    g.my_address().await.unwrap();
    assert_eq!(stub.token_calls.load(Ordering::SeqCst), 2);
}

#[tokio::test]
async fn server_error_has_status_only() {
    let g = start(Stub {
        fail_500: true,
        ..Stub::default()
    })
    .await;
    let err = g.my_address().await.unwrap_err();
    assert_eq!(err, GmailError::Http("gmail 500".into()));
    assert!(!err.to_string().contains("SECRET"));
}

#[tokio::test]
async fn not_connected_without_account() {
    let pool = open_memory_db().await.unwrap();
    let tokens = TokenSource::with_endpoint(
        pool,
        GoogleClient {
            client_id: "i".into(),
            client_secret: "s".into(),
        },
        "http://127.0.0.1:1/token".into(),
        Arc::new(now),
    );
    let g = HttpGmail::with_base(tokens, "http://127.0.0.1:1".into());
    assert_eq!(g.my_address().await.unwrap_err(), GmailError::NotConnected);
}
