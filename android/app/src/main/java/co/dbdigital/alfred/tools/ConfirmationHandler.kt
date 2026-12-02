package co.dbdigital.alfred.tools

import kotlinx.serialization.json.JsonObject

fun interface ConfirmationHandler {
    suspend fun confirm(tool: ToolDefinition, args: JsonObject): Boolean
}
