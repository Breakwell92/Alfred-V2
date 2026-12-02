package co.dbdigital.alfred.tools

import kotlinx.serialization.json.JsonObject

interface LocalTool {
    val definition: ToolDefinition
    suspend fun call(args: JsonObject): ToolResult
}
