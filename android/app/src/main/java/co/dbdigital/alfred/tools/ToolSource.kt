package co.dbdigital.alfred.tools

import kotlinx.serialization.json.JsonObject

interface ToolSource {
    val id: String
    suspend fun listTools(): List<ToolDefinition>
    suspend fun callTool(name: String, args: JsonObject): ToolResult
    suspend fun prepare(name: String, args: JsonObject): Prepared = Prepared.Refused("That can't be confirmed.")
}
