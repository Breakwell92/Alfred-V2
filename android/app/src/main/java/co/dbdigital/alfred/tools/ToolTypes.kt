package co.dbdigital.alfred.tools

import kotlinx.serialization.json.JsonObject

data class ToolDefinition(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val requiresConfirmation: Boolean = false,
)

/** Mirrors MCP CallToolResult (text parts only). */
data class ToolResult(val content: List<String>, val isError: Boolean = false)
