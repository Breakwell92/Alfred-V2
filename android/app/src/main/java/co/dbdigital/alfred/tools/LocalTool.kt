package co.dbdigital.alfred.tools

import kotlinx.serialization.json.JsonObject

interface LocalTool {
    val definition: ToolDefinition
    suspend fun call(args: JsonObject): ToolResult
}

/** A tool that resolves and previews its arguments so Dan can confirm them before it runs. */
interface ConfirmableTool : LocalTool {
    suspend fun prepare(args: JsonObject): Prepared
}
