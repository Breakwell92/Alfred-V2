package co.dbdigital.alfred.remote

import co.dbdigital.alfred.tools.ToolDefinition
import co.dbdigital.alfred.tools.ToolResult
import kotlinx.serialization.json.JsonObject
import java.io.IOException

/** A client for one MCP server's tools. */
interface McpClient {
    suspend fun listTools(): List<ToolDefinition>
    suspend fun callTool(name: String, args: JsonObject): ToolResult
    suspend fun close()
}

/** The MCP server failed at the protocol level (JSON-RPC error, bad response, unexpected HTTP status). */
open class McpException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The server rejected the bearer token (HTTP 401). */
class McpAuthException : McpException("Token rejected")
