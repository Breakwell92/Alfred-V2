//! Gmail REST client (behind a trait so the MCP tools can be tested with a fake) and the
//! pure helpers for reading message bodies and building outgoing RFC 822 text.
//!
//! Tokens and message content are never logged, and error strings carry no response bodies.

use std::time::Duration;

use async_trait::async_trait;
use base64::Engine;
use base64::engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD};
use serde_json::Value;

use crate::google::{GMAIL_BASE, GmailError, TokenSource};

const HTTP_TIMEOUT: Duration = Duration::from_secs(30);
const USER_PATH: &str = "/gmail/v1/users/me";
const CUT_NOTE: &str = "\n(cut short)";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EmailSummary {
    pub id: String,
    /// Sender's display name, or the address when there is no name.
    pub from_name: String,
    pub subject: String,
    pub date_ms: i64,
    pub snippet: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Email {
    pub id: String,
    /// `None` when Gmail gives no thread (or an empty one).
    pub thread_id: Option<String>,
    /// The RFC 822 `Message-ID` header (angle brackets included).
    pub message_id_header: String,
    /// The `References` header, empty when absent.
    pub references: String,
    /// Sender's display name, or the address when there is no name.
    pub from: String,
    pub from_address: String,
    pub to: String,
    pub subject: String,
    pub date_ms: i64,
    /// Plain-text body (untrimmed).
    pub body: String,
}

#[async_trait]
pub trait GmailApi: Send + Sync {
    async fn list(&self, query: &str, max: u32) -> Result<Vec<EmailSummary>, GmailError>;
    async fn get(&self, id: &str) -> Result<Email, GmailError>;
    /// `raw` is the RFC 822 text; it is base64url-encoded here.
    async fn send(&self, raw: String, thread_id: Option<String>) -> Result<(), GmailError>;
    async fn my_address(&self) -> Result<String, GmailError>;
}

pub fn default_query() -> &'static str {
    "in:inbox category:primary is:unread newer_than:3d"
}

// ---------------------------------------------------------------------------
// HTTP client
// ---------------------------------------------------------------------------

pub struct HttpGmail {
    tokens: TokenSource,
    base: String,
    http: reqwest::Client,
}

impl HttpGmail {
    pub fn new(tokens: TokenSource) -> Self {
        Self::with_base(tokens, GMAIL_BASE.to_string())
    }

    /// For tests: a stub Gmail at `base` (scheme and host only, e.g. `http://127.0.0.1:4000`).
    pub fn with_base(tokens: TokenSource, base: String) -> Self {
        HttpGmail {
            tokens,
            base,
            http: reqwest::Client::builder()
                .timeout(HTTP_TIMEOUT)
                .build()
                .expect("building HTTP client"),
        }
    }

    fn url(&self, segments: &[&str], params: &[(&str, &str)]) -> Result<url::Url, GmailError> {
        let mut url = url::Url::parse(&format!("{}{USER_PATH}", self.base))
            .map_err(|_| GmailError::Http("gmail bad url".into()))?;
        url.path_segments_mut()
            .map_err(|_| GmailError::Http("gmail bad url".into()))?
            .extend(segments);
        if !params.is_empty() {
            url.query_pairs_mut().extend_pairs(params);
        }
        Ok(url)
    }

    /// Sends with a bearer token; on 401 drops the cached token and retries once.
    async fn call(
        &self,
        url: url::Url,
        body: Option<&Value>,
    ) -> Result<reqwest::Response, GmailError> {
        let mut attempt = 0;
        loop {
            let token = self.tokens.access_token().await?;
            let req = match body {
                Some(b) => self.http.post(url.clone()).json(b),
                None => self.http.get(url.clone()),
            };
            let resp = req
                .bearer_auth(token)
                .send()
                .await
                .map_err(|_| GmailError::Http("gmail unreachable".into()))?;
            if resp.status() == reqwest::StatusCode::UNAUTHORIZED && attempt == 0 {
                attempt += 1;
                self.tokens.forget().await;
                continue;
            }
            return Ok(resp);
        }
    }

    async fn json(&self, url: url::Url, body: Option<&Value>) -> Result<Value, GmailError> {
        let resp = self.call(url, body).await?;
        let status = resp.status();
        if status == reqwest::StatusCode::NOT_FOUND {
            return Err(GmailError::NotFound);
        }
        if !status.is_success() {
            return Err(GmailError::Http(format!("gmail {}", status.as_u16())));
        }
        resp.json()
            .await
            .map_err(|_| GmailError::Http("gmail unreadable reply".into()))
    }
}

fn header_value(payload: &Value, name: &str) -> String {
    payload["headers"]
        .as_array()
        .and_then(|hs| {
            hs.iter().find(|h| {
                h["name"]
                    .as_str()
                    .is_some_and(|n| n.eq_ignore_ascii_case(name))
            })
        })
        .and_then(|h| h["value"].as_str())
        .unwrap_or_default()
        .trim()
        .to_string()
}

fn internal_date_ms(msg: &Value) -> i64 {
    msg["internalDate"]
        .as_str()
        .and_then(|s| s.parse().ok())
        .unwrap_or(0)
}

/// Splits `Name <addr>` / `"Name" <addr>` / `addr` into `(name, address)`.
pub fn split_address(raw: &str) -> (String, String) {
    let raw = raw.trim();
    if let (Some(open), Some(close)) = (raw.rfind('<'), raw.rfind('>'))
        && open < close
    {
        let name = raw[..open].trim().trim_matches('"').trim().to_string();
        return (name, raw[open + 1..close].trim().to_string());
    }
    (String::new(), raw.to_string())
}

fn display_name(name: String, address: &str) -> String {
    if name.is_empty() {
        address.to_string()
    } else {
        name
    }
}

#[async_trait]
impl GmailApi for HttpGmail {
    async fn list(&self, query: &str, max: u32) -> Result<Vec<EmailSummary>, GmailError> {
        let max = max.to_string();
        let url = self.url(&["messages"], &[("q", query), ("maxResults", &max)])?;
        let listing = self.json(url, None).await?;
        let mut out = Vec::new();
        for item in listing["messages"].as_array().into_iter().flatten() {
            let Some(id) = item["id"].as_str() else {
                continue;
            };
            let url = self.url(
                &["messages", id],
                &[
                    ("format", "metadata"),
                    ("metadataHeaders", "From"),
                    ("metadataHeaders", "Subject"),
                    ("metadataHeaders", "Date"),
                ],
            )?;
            let msg = match self.json(url, None).await {
                Ok(m) => m,
                // Deleted between the listing and the fetch.
                Err(GmailError::NotFound) => continue,
                Err(e) => return Err(e),
            };
            let (name, address) = split_address(&header_value(&msg["payload"], "From"));
            out.push(EmailSummary {
                id: id.to_string(),
                from_name: display_name(name, &address),
                subject: header_value(&msg["payload"], "Subject"),
                date_ms: internal_date_ms(&msg),
                snippet: msg["snippet"].as_str().unwrap_or_default().to_string(),
            });
        }
        Ok(out)
    }

    async fn get(&self, id: &str) -> Result<Email, GmailError> {
        let url = self.url(&["messages", id], &[("format", "full")])?;
        let msg = self.json(url, None).await?;
        let payload = &msg["payload"];
        let (name, address) = split_address(&header_value(payload, "From"));
        Ok(Email {
            id: id.to_string(),
            thread_id: msg["threadId"]
                .as_str()
                .map(str::trim)
                .filter(|t| !t.is_empty())
                .map(str::to_string),
            message_id_header: header_value(payload, "Message-ID"),
            references: header_value(payload, "References"),
            from: display_name(name, &address),
            from_address: address,
            to: header_value(payload, "To"),
            subject: header_value(payload, "Subject"),
            date_ms: internal_date_ms(&msg),
            body: plain_body(payload),
        })
    }

    async fn send(&self, raw: String, thread_id: Option<String>) -> Result<(), GmailError> {
        let mut body = serde_json::json!({ "raw": URL_SAFE_NO_PAD.encode(raw) });
        if let Some(t) = thread_id {
            body["threadId"] = Value::String(t);
        }
        let url = self.url(&["messages", "send"], &[])?;
        self.json(url, Some(&body)).await.map(|_| ())
    }

    async fn my_address(&self) -> Result<String, GmailError> {
        let profile = self.json(self.url(&["profile"], &[])?, None).await?;
        profile["emailAddress"]
            .as_str()
            .map(str::to_string)
            .ok_or_else(|| GmailError::Http("gmail profile without address".into()))
    }
}

// ---------------------------------------------------------------------------
// Reading bodies
// ---------------------------------------------------------------------------

fn decode_part(part: &Value) -> Option<String> {
    let data = part["body"]["data"].as_str()?;
    // Gmail uses URL-safe base64, sometimes padded.
    let bytes = URL_SAFE_NO_PAD.decode(data.trim_end_matches('=')).ok()?;
    Some(String::from_utf8_lossy(&bytes).into_owned())
}

/// First part (depth first) with this MIME type that has non-blank text and is not an
/// attachment. A blank part counts as absent, so a blank `text/plain` falls back to HTML.
fn find_part(part: &Value, mime: &str) -> Option<String> {
    let is_attachment = part["filename"].as_str().is_some_and(|f| !f.is_empty());
    if !is_attachment
        && part["mimeType"]
            .as_str()
            .is_some_and(|m| m.eq_ignore_ascii_case(mime))
        && let Some(text) = decode_part(part).filter(|t| !t.trim().is_empty())
    {
        return Some(text);
    }
    part["parts"]
        .as_array()
        .into_iter()
        .flatten()
        .find_map(|p| find_part(p, mime))
}

/// The readable text of a Gmail message payload: the first `text/plain` part anywhere in
/// the tree, else the first `text/html` part reduced to text.
pub fn plain_body(payload: &Value) -> String {
    if let Some(text) = find_part(payload, "text/plain") {
        return text;
    }
    find_part(payload, "text/html")
        .map(|h| strip_html(&h))
        .unwrap_or_default()
}

/// A small HTML-to-text pass: not a parser, just enough for mail bodies.
pub fn strip_html(html: &str) -> String {
    let mut out = String::with_capacity(html.len());
    let mut rest = html;
    while let Some(lt) = rest.find('<') {
        out.push_str(&rest[..lt]);
        rest = &rest[lt..];
        if let Some(after) = rest.strip_prefix("<!--") {
            rest = after.find("-->").map_or("", |i| &after[i + 3..]);
            continue;
        }
        let Some(gt) = rest.find('>') else {
            // A stray '<' with no tag end: keep it as text.
            out.push_str(rest);
            rest = "";
            break;
        };
        let tag = &rest[1..gt];
        rest = &rest[gt + 1..];
        let closing = tag.starts_with('/');
        let name: String = tag
            .trim_start_matches('/')
            .chars()
            .take_while(|c| c.is_ascii_alphanumeric())
            .collect::<String>()
            .to_ascii_lowercase();
        match name.as_str() {
            "script" | "style" if !closing => {
                let close = format!("</{name}");
                let lower = rest.to_ascii_lowercase();
                rest = match lower.find(&close) {
                    Some(i) => rest[i..].find('>').map_or("", |j| &rest[i + j + 1..]),
                    None => "",
                };
            }
            "br" => out.push('\n'),
            "p" | "div" | "li" if closing => out.push('\n'),
            _ => {}
        }
    }
    out.push_str(rest);
    collapse_whitespace(&decode_entities(&out))
}

/// Decodes the common named entities and numeric references (Gmail snippets carry them).
pub fn decode_entities(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut rest = s;
    while let Some(amp) = rest.find('&') {
        out.push_str(&rest[..amp]);
        rest = &rest[amp..];
        let decoded = rest.find(';').filter(|&i| i <= 8).and_then(|semi| {
            let ch = match &rest[1..semi] {
                "amp" => '&',
                "lt" => '<',
                "gt" => '>',
                "quot" => '"',
                "apos" => '\'',
                "nbsp" => ' ',
                num => {
                    let code = num.strip_prefix('#')?;
                    let n = match code.strip_prefix(['x', 'X']) {
                        Some(hex) => u32::from_str_radix(hex, 16).ok()?,
                        None => code.parse().ok()?,
                    };
                    char::from_u32(n)?
                }
            };
            Some((ch, semi))
        });
        match decoded {
            Some((ch, semi)) => {
                out.push(ch);
                rest = &rest[semi + 1..];
            }
            None => {
                out.push('&');
                rest = &rest[1..];
            }
        }
    }
    out.push_str(rest);
    out
}

/// Trims each line, squeezes runs of spaces, and keeps at most one blank line in a row.
fn collapse_whitespace(s: &str) -> String {
    let mut lines: Vec<String> = Vec::new();
    let mut blank = false;
    for line in s.replace('\u{a0}', " ").lines() {
        let line = line.split_whitespace().collect::<Vec<_>>().join(" ");
        if line.is_empty() {
            blank = true;
            continue;
        }
        if blank && !lines.is_empty() {
            lines.push(String::new());
        }
        blank = false;
        lines.push(line);
    }
    lines.join("\n")
}

/// Cuts `s` to at most `max` characters (never mid-character), preferring the last
/// whitespace before the limit, and appends a note when anything was dropped.
pub fn trim_body(s: &str, max: usize) -> String {
    let Some((byte_limit, _)) = s.char_indices().nth(max) else {
        return s.to_string();
    };
    let head = &s[..byte_limit];
    let kept = match head.rfind(char::is_whitespace) {
        Some(i) if i > 0 => &head[..i],
        _ => head,
    };
    format!("{}{CUT_NOTE}", kept.trim_end())
}

// ---------------------------------------------------------------------------
// Building messages
// ---------------------------------------------------------------------------

/// Header values must stay on one line: CR and LF become spaces.
fn one_line(s: &str) -> String {
    s.replace(['\r', '\n'], " ").trim().to_string()
}

/// RFC 2047 encoded-words for non-ASCII text; plain text is left alone.
fn encode_subject(subject: &str) -> String {
    let subject = one_line(subject);
    if subject.is_ascii() {
        return subject;
    }
    let mut words = Vec::new();
    let mut chunk = String::new();
    for ch in subject.chars() {
        if chunk.len() + ch.len_utf8() > 45 {
            words.push(std::mem::take(&mut chunk));
        }
        chunk.push(ch);
    }
    words.push(chunk);
    words
        .iter()
        .map(|w| format!("=?UTF-8?B?{}?=", STANDARD.encode(w)))
        .collect::<Vec<_>>()
        .join("\r\n ")
}

/// Body as CRLF text, base64-encoded (76-column lines) so any UTF-8 survives transport.
fn encode_body(body: &str) -> String {
    let crlf = body
        .replace("\r\n", "\n")
        .replace('\r', "\n")
        .replace('\n', "\r\n");
    let encoded = STANDARD.encode(crlf);
    encoded
        .as_bytes()
        .chunks(76)
        .map(|c| std::str::from_utf8(c).expect("base64 is ASCII"))
        .collect::<Vec<_>>()
        .join("\r\n")
}

fn assemble(headers: &[(&str, String)], body: &str) -> String {
    let mut out = String::new();
    for (k, v) in headers {
        out.push_str(&format!("{k}: {v}\r\n"));
    }
    out.push_str("MIME-Version: 1.0\r\n");
    out.push_str("Content-Type: text/plain; charset=UTF-8\r\n");
    out.push_str("Content-Transfer-Encoding: base64\r\n\r\n");
    out.push_str(&encode_body(body));
    out
}

/// The first address in an address-list header (`To`), as `(name, address)`. Commas inside
/// quotes or angle brackets do not split. `None` when the header has no address.
pub fn first_address(header: &str) -> Option<(String, String)> {
    let (mut quoted, mut angled) = (false, false);
    let mut end = header.len();
    for (i, ch) in header.char_indices() {
        match ch {
            '"' => quoted = !quoted,
            '<' if !quoted => angled = true,
            '>' if !quoted => angled = false,
            ',' if !quoted && !angled => {
                end = i;
                break;
            }
            _ => {}
        }
    }
    let (name, address) = split_address(&header[..end]);
    (!address.is_empty()).then_some((name, address))
}

/// The subject of a reply: the original's, with `Re: ` added unless it already has one.
pub fn reply_subject(original: &Email) -> String {
    let subject = one_line(&original.subject);
    if subject.to_ascii_lowercase().starts_with("re:") {
        subject
    } else {
        format!("Re: {subject}")
    }
}

/// A reply to `original`: to its sender, `Re:` subject, threaded by `In-Reply-To`/`References`.
pub fn build_reply(original: &Email, from: &str, body: &str) -> String {
    build_reply_to(original, from, &original.from_address, body)
}

/// A reply to `original` addressed to `to`, threaded like [`build_reply`].
pub fn build_reply_to(original: &Email, from: &str, to: &str, body: &str) -> String {
    let subject = reply_subject(original);
    let id = one_line(&original.message_id_header);
    let refs = [one_line(&original.references), id.clone()]
        .into_iter()
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(" ");
    let mut headers = vec![
        ("From", one_line(from)),
        ("To", one_line(to)),
        ("Subject", encode_subject(&subject)),
    ];
    if !id.is_empty() {
        headers.push(("In-Reply-To", id));
    }
    if !refs.is_empty() {
        headers.push(("References", refs));
    }
    assemble(&headers, body)
}

pub fn build_new(from: &str, to: &str, subject: &str, body: &str) -> String {
    assemble(
        &[
            ("From", one_line(from)),
            ("To", one_line(to)),
            ("Subject", encode_subject(subject)),
        ],
        body,
    )
}
