use rmcp::{tool, tool_router};

use super::Alfred;

#[tool_router(router = system_router, vis = "pub(super)")]
impl Alfred {
    #[tool(description = "Check the Alfred server is reachable. Replies \"pong\".")]
    async fn ping(&self) -> String {
        "pong".to_string()
    }
}
