//! MCP endpoint: an rmcp tool server named `alfred`, served over streamable HTTP.
//! Every reply is a short spoken sentence; failures are tool results with `isError`.

mod facts;
mod gmail;
mod lists;
mod people;
mod reminders;
mod system;

use std::sync::Arc;

use chrono_tz::Tz;
use rmcp::handler::server::router::tool::ToolRouter;
use rmcp::transport::streamable_http_server::{
    StreamableHttpServerConfig, StreamableHttpService, session::local::LocalSessionManager,
};
use rmcp::{ServerHandler, tool_handler};
use sqlx::SqlitePool;

use crate::Clock;
use crate::gmail::GmailApi;

/// Tool result: `Ok` is the spoken reply, `Err` becomes an `isError` tool result.
pub(crate) type Reply = Result<String, String>;

#[derive(Clone)]
pub struct Alfred {
    pool: SqlitePool,
    tz: Tz,
    now: Clock,
    gmail: Option<Arc<dyn GmailApi>>,
    tool_router: ToolRouter<Self>,
}

impl Alfred {
    pub fn new(pool: SqlitePool, tz: Tz, now: Clock, gmail: Option<Arc<dyn GmailApi>>) -> Self {
        Self {
            pool,
            tz,
            now,
            gmail,
            tool_router: Self::system_router()
                + Self::lists_router()
                + Self::people_router()
                + Self::facts_router()
                + Self::reminders_router()
                + Self::gmail_router(),
        }
    }
}

#[tool_handler(router = self.tool_router, name = "alfred")]
impl ServerHandler for Alfred {}

/// The streamable-HTTP service with stateful sessions (`Mcp-Session-Id`).
///
/// Host validation is off: the server only binds loopback and Tailscale `serve`
/// forwards requests with the tailnet hostname, which the default loopback allowlist
/// would reject. The bearer token (checked before this service) is the gate, and a
/// DNS-rebinding page cannot supply it.
pub fn service(
    pool: SqlitePool,
    tz: Tz,
    now: Clock,
    gmail: Option<Arc<dyn GmailApi>>,
) -> StreamableHttpService<Alfred, LocalSessionManager> {
    StreamableHttpService::new(
        move || Ok(Alfred::new(pool.clone(), tz, now.clone(), gmail.clone())),
        Arc::new(LocalSessionManager::default()),
        StreamableHttpServerConfig::default().disable_allowed_hosts(),
    )
}
