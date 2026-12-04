mod common;

use std::sync::{Arc, Mutex};

use alfred_server::gmail::{Email, EmailSummary, GmailApi, default_query};
use alfred_server::google::GmailError;
use alfred_server::time::parse_local;
use async_trait::async_trait;
use base64::Engine;
use base64::engine::general_purpose::STANDARD;
use chrono_tz::Europe::London;
use common::Client;
use serde_json::{Value, json};

const NOT_CONNECTED: &str = "Gmail isn't connected. Run google-login on the Mac.";
const NEED_ADDRESS: &str = "I need an email address for that. Use find_contact first.";

/// Thursday 3 December 2026, 10:00 London (GMT).
fn now() -> i64 {
    at("2026-12-03T10:00")
}

fn at(local: &str) -> i64 {
    parse_local(local, London).unwrap().1
}

#[derive(Default)]
struct FakeGmail {
    summaries: Vec<EmailSummary>,
    emails: Vec<Email>,
    not_connected: bool,
    listed: Mutex<Vec<(String, u32)>>,
    sent: Mutex<Vec<(String, Option<String>)>>,
}

#[async_trait]
impl GmailApi for FakeGmail {
    async fn list(&self, query: &str, max: u32) -> Result<Vec<EmailSummary>, GmailError> {
        if self.not_connected {
            return Err(GmailError::NotConnected);
        }
        self.listed.lock().unwrap().push((query.to_string(), max));
        Ok(self.summaries.clone())
    }

    async fn get(&self, id: &str) -> Result<Email, GmailError> {
        if self.not_connected {
            return Err(GmailError::NotConnected);
        }
        self.emails
            .iter()
            .find(|e| e.id == id)
            .cloned()
            .ok_or(GmailError::NotFound)
    }

    async fn send(&self, raw: String, thread_id: Option<String>) -> Result<(), GmailError> {
        if self.not_connected {
            return Err(GmailError::NotConnected);
        }
        self.sent.lock().unwrap().push((raw, thread_id));
        Ok(())
    }

    async fn my_address(&self) -> Result<String, GmailError> {
        if self.not_connected {
            return Err(GmailError::NotConnected);
        }
        Ok("dan@example.com".into())
    }
}

fn kate_email() -> Email {
    Email {
        id: "m1".into(),
        thread_id: Some("t1".into()),
        message_id_header: "<orig@mail.example>".into(),
        references: "<older@mail.example>".into(),
        from: "Kate Lee".into(),
        from_address: "kate@example.com".into(),
        to: "Dan <dan@example.com>".into(),
        subject: "Lunch on Friday".into(),
        date_ms: at("2026-12-03T08:15"),
        body: "Are we still on for lunch?".into(),
    }
}

/// An email Dan sent himself, to two people.
fn own_email() -> Email {
    Email {
        id: "m2".into(),
        thread_id: Some("t2".into()),
        message_id_header: "<mine@mail.example>".into(),
        references: String::new(),
        from: "Dan".into(),
        from_address: "Dan@Example.com".into(),
        to: "\"Smith, Jo\" <jo@example.com>, sam@example.com".into(),
        subject: "Re: Plans".into(),
        date_ms: at("2026-12-01T18:00"),
        body: "See you then.".into(),
    }
}

fn fake() -> FakeGmail {
    FakeGmail {
        summaries: vec![
            EmailSummary {
                id: "m1".into(),
                from_name: "Kate Lee".into(),
                subject: "Lunch on Friday".into(),
                date_ms: at("2026-12-03T08:15"),
                snippet: "Are we still on for lunch?".into(),
            },
            EmailSummary {
                id: "m3".into(),
                from_name: "Bank".into(),
                subject: "".into(),
                date_ms: at("2026-12-02T17:00"),
                snippet: "Your statement &amp; balance".into(),
            },
        ],
        emails: vec![kate_email(), own_email()],
        ..Default::default()
    }
}

async fn client(gmail: Arc<FakeGmail>) -> Client {
    Client::connect_with_gmail(now(), Some(gmail)).await
}

/// Splits a built message into (headers, decoded body).
fn parse(raw: &str) -> (Vec<(String, String)>, String) {
    let (head, body) = raw.split_once("\r\n\r\n").expect("blank line");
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

#[tokio::test]
async fn tools_list_marks_only_send_tools() {
    let mut c = client(Arc::new(fake())).await;
    let reply = c.rpc("tools/list", json!({})).await;
    let tools = reply["result"]["tools"].as_array().unwrap();
    for name in [
        "list_emails",
        "read_email",
        "reply_email",
        "send_email",
        "preview_email",
    ] {
        assert!(tools.iter().any(|t| t["name"] == name), "missing {name}");
    }
    for t in tools {
        let name = t["name"].as_str().unwrap();
        let meta = &t["_meta"];
        match name {
            "send_email" | "reply_email" => {
                assert_eq!(
                    meta,
                    &json!({"alfred/requiresConfirmation": true}),
                    "{name}"
                );
            }
            "preview_email" => assert_eq!(meta, &json!({"alfred/hidden": true})),
            _ => assert!(meta.is_null(), "{name} has _meta {meta}"),
        }
    }
}

#[tokio::test]
async fn list_defaults_to_spec_query_and_max_10() {
    let g = Arc::new(fake());
    let mut c = client(g.clone()).await;
    let text = c.ok("list_emails", json!({})).await;
    assert_eq!(
        text,
        "Kate Lee: Lunch on Friday (today at 8:15am) — Are we still on for lunch? [id m1]\n\
         Bank: (no subject) (yesterday at 5pm) — Your statement & balance [id m3]"
    );
    c.ok("list_emails", json!({"query": "  ", "max": null}))
        .await;
    assert_eq!(
        *g.listed.lock().unwrap(),
        vec![
            (default_query().to_string(), 10),
            (default_query().to_string(), 10)
        ]
    );
}

#[tokio::test]
async fn list_passes_query() {
    let g = Arc::new(fake());
    let mut c = client(g.clone()).await;
    c.ok("list_emails", json!({"query": "from:kate", "max": 3}))
        .await;
    c.ok(
        "list_emails",
        json!({"query": "subject:invoice", "max": 50}),
    )
    .await;
    c.ok("list_emails", json!({"max": 0})).await;
    assert_eq!(
        *g.listed.lock().unwrap(),
        vec![
            ("from:kate".to_string(), 3),
            ("subject:invoice".to_string(), 10),
            (default_query().to_string(), 1),
        ]
    );
}

#[tokio::test]
async fn list_none_is_no_new_email() {
    let g = Arc::new(FakeGmail::default());
    let mut c = client(g).await;
    assert_eq!(c.ok("list_emails", json!({})).await, "No new email.");
}

#[tokio::test]
async fn read_formats_email() {
    let mut g = fake();
    let mut long = kate_email();
    long.id = "long".into();
    long.body = "word ".repeat(1000);
    g.emails.push(long);
    let mut c = client(Arc::new(g)).await;
    assert_eq!(
        c.ok("read_email", json!({"id": "m1"})).await,
        "From Kate Lee <kate@example.com>, to Dan <dan@example.com>, today at 8:15am. \
         Subject: Lunch on Friday.\nAre we still on for lunch?"
    );
    let text = c.ok("read_email", json!({"id": "long"})).await;
    let body = text.split_once('\n').unwrap().1;
    assert!(body.ends_with("(cut short)"), "{body}");
    assert!(body.chars().count() <= 2000 + "\n(cut short)".len());

    let (text, err) = c.call("read_email", json!({"id": "nope"})).await;
    assert!(err);
    assert_eq!(text, "That email wasn't found.");
}

#[tokio::test]
async fn reply_sends_threaded_raw() {
    let g = Arc::new(fake());
    let mut c = client(g.clone()).await;
    assert_eq!(
        c.ok(
            "reply_email",
            json!({"id": "m1", "body": "Yes, see you at one."})
        )
        .await,
        "Sent."
    );
    let sent = g.sent.lock().unwrap();
    assert_eq!(sent.len(), 1);
    let (raw, thread) = &sent[0];
    assert_eq!(thread.as_deref(), Some("t1"));
    let (h, body) = parse(raw);
    assert_eq!(header(&h, "From"), "dan@example.com");
    assert_eq!(header(&h, "To"), "kate@example.com");
    assert_eq!(header(&h, "Subject"), "Re: Lunch on Friday");
    assert_eq!(header(&h, "In-Reply-To"), "<orig@mail.example>");
    assert_eq!(
        header(&h, "References"),
        "<older@mail.example> <orig@mail.example>"
    );
    assert_eq!(body, "Yes, see you at one.");
}

#[tokio::test]
async fn reply_to_own_email_goes_to_first_to() {
    let g = Arc::new(fake());
    let mut c = client(g.clone()).await;
    let preview = c
        .ok(
            "preview_email",
            json!({"tool": "reply_email", "args": {"id": "m2", "body": "Running late."}}),
        )
        .await;
    let preview: Value = serde_json::from_str(&preview).unwrap();
    assert_eq!(
        preview,
        json!({"kind": "Reply", "recipient": "Smith, Jo <jo@example.com>",
               "subject": "Re: Plans", "body": "Running late."})
    );
    c.ok("reply_email", json!({"id": "m2", "body": "Running late."}))
        .await;
    let sent = g.sent.lock().unwrap();
    let (h, _) = parse(&sent[0].0);
    assert_eq!(header(&h, "To"), "jo@example.com");
    assert_eq!(header(&h, "Subject"), "Re: Plans");
}

#[tokio::test]
async fn reply_errors() {
    let g = Arc::new(fake());
    let mut c = client(g.clone()).await;
    let (text, err) = c
        .call("reply_email", json!({"id": "nope", "body": "x"}))
        .await;
    assert!(err);
    assert_eq!(text, "That email wasn't found.");
    let (text, err) = c
        .call("reply_email", json!({"id": "m1", "body": "  "}))
        .await;
    assert!(err);
    assert_eq!(text, "What should the email say?");
    assert!(g.sent.lock().unwrap().is_empty());
}

#[tokio::test]
async fn send_requires_address() {
    let g = Arc::new(fake());
    let mut c = client(g.clone()).await;
    for to in [
        "Kate",
        "kate at example.com",
        "Kate <kate@example.com>",
        "kate@example.com, sam@example.com",
        "kate@@example.com",
        "kate @example.com",
        "",
    ] {
        let (text, err) = c
            .call(
                "send_email",
                json!({"to": to, "subject": "Hi", "body": "Hello"}),
            )
            .await;
        assert!(err, "{to}");
        assert_eq!(text, NEED_ADDRESS, "{to}");
        let (text, err) = c
            .call(
                "preview_email",
                json!({"tool": "send_email", "args": {"to": to, "subject": "Hi", "body": "Hello"}}),
            )
            .await;
        assert!(err, "preview {to}");
        assert_eq!(text, NEED_ADDRESS, "preview {to}");
    }
    assert!(g.sent.lock().unwrap().is_empty());
}

#[tokio::test]
async fn send_sends_new_message() {
    let g = Arc::new(fake());
    let mut c = client(g.clone()).await;
    assert_eq!(
        c.ok(
            "send_email",
            json!({"to": " kate@example.com ", "subject": "Dinner", "body": "Free on Saturday?"})
        )
        .await,
        "Sent."
    );
    let sent = g.sent.lock().unwrap();
    let (raw, thread) = &sent[0];
    assert_eq!(thread, &None);
    let (h, body) = parse(raw);
    assert_eq!(header(&h, "From"), "dan@example.com");
    assert_eq!(header(&h, "To"), "kate@example.com");
    assert_eq!(header(&h, "Subject"), "Dinner");
    assert_eq!(body, "Free on Saturday?");
}

#[tokio::test]
async fn preview_reply_names_original_sender() {
    let g = Arc::new(fake());
    let mut c = client(g.clone()).await;
    let text = c
        .ok(
            "preview_email",
            json!({"tool": "reply_email", "args": {"id": "m1", "body": "Yes, see you at one."}}),
        )
        .await;
    let preview: Value = serde_json::from_str(&text).unwrap();
    assert_eq!(
        preview,
        json!({"kind": "Reply", "recipient": "Kate Lee <kate@example.com>",
               "subject": "Re: Lunch on Friday", "body": "Yes, see you at one."})
    );
    assert!(g.sent.lock().unwrap().is_empty(), "preview must not send");
}

#[tokio::test]
async fn preview_send_echoes_args() {
    let g = Arc::new(fake());
    let mut c = client(g.clone()).await;
    let text = c
        .ok(
            "preview_email",
            json!({"tool": "send_email",
                   "args": {"to": "kate@example.com", "subject": "Dinner", "body": "Free on Saturday?"}}),
        )
        .await;
    let preview: Value = serde_json::from_str(&text).unwrap();
    assert_eq!(
        preview,
        json!({"kind": "Email", "recipient": "kate@example.com",
               "subject": "Dinner", "body": "Free on Saturday?"})
    );
    assert!(g.sent.lock().unwrap().is_empty(), "preview must not send");
}

#[tokio::test]
async fn preview_rejects_unknown_tool_and_bad_args() {
    let mut c = client(Arc::new(fake())).await;
    for args in [
        json!({"tool": "list_emails", "args": {}}),
        json!({"tool": "send_text", "args": {"to": "Kate", "body": "hi"}}),
        json!({"tool": "send_email", "args": {"to": "kate@example.com"}}),
        json!({"tool": "reply_email", "args": "m1"}),
        json!({"tool": "reply_email", "args": {"id": 7, "body": "x"}}),
    ] {
        let (text, err) = c.call("preview_email", args.clone()).await;
        assert!(err, "{args}");
        assert!(!text.is_empty(), "{args}");
    }
}

#[tokio::test]
async fn not_connected_message() {
    // No Google client configured at all.
    let mut c = Client::connect_with_gmail(now(), None).await;
    for (tool, args) in [
        ("list_emails", json!({})),
        ("read_email", json!({"id": "m1"})),
        ("reply_email", json!({"id": "m1", "body": "x"})),
        (
            "send_email",
            json!({"to": "kate@example.com", "subject": "s", "body": "b"}),
        ),
        (
            "preview_email",
            json!({"tool": "reply_email", "args": {"id": "m1", "body": "x"}}),
        ),
    ] {
        let (text, err) = c.call(tool, args).await;
        assert!(err, "{tool}");
        assert_eq!(text, NOT_CONNECTED, "{tool}");
    }

    // Configured but never signed in (or Google rejected the token).
    let g = Arc::new(FakeGmail {
        not_connected: true,
        ..fake()
    });
    let mut c = client(g).await;
    for (tool, args) in [
        ("list_emails", json!({})),
        ("read_email", json!({"id": "m1"})),
        ("reply_email", json!({"id": "m1", "body": "x"})),
        (
            "send_email",
            json!({"to": "kate@example.com", "subject": "s", "body": "b"}),
        ),
    ] {
        let (text, err) = c.call(tool, args).await;
        assert!(err, "{tool}");
        assert_eq!(text, NOT_CONNECTED, "{tool}");
    }
}

#[tokio::test]
async fn preview_and_send_use_the_same_one_line_subject() {
    let g = Arc::new(fake());
    let mut c = client(g.clone()).await;
    let args =
        json!({"to": "kate@example.com", "subject": " Dinner\non Saturday ", "body": " Free? \n"});
    let text = c
        .ok(
            "preview_email",
            json!({"tool": "send_email", "args": args.clone()}),
        )
        .await;
    let preview: Value = serde_json::from_str(&text).unwrap();
    assert_eq!(preview["subject"], "Dinner on Saturday");
    assert_eq!(preview["body"], "Free?");
    c.ok("send_email", args).await;
    let sent = g.sent.lock().unwrap();
    let (h, body) = parse(&sent[0].0);
    assert_eq!(header(&h, "Subject"), "Dinner on Saturday");
    assert_eq!(body, "Free?");
}
