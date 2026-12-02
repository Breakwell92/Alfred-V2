package co.dbdigital.alfred.tools

import kotlinx.serialization.json.JsonObject

interface ToolSource {
    val id: String
    suspend fun listTools(): List<ToolDefinition>
    suspend fun callTool(name: String, args: JsonObject): ToolResult
}
