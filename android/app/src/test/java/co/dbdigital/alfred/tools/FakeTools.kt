package co.dbdigital.alfred.tools

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject

class FakeLocalTool(
    name: String,
    private val handler: suspend (JsonObject) -> ToolResult = { ToolResult(listOf("ok:$name")) },
    requiresConfirmation: Boolean = false,
) : LocalTool {
    override val definition = ToolDefinition(name, "fake $name", buildJsonObject { }, requiresConfirmation)
    override suspend fun call(args: JsonObject): ToolResult = handler(args)
}

fun registryOf(vararg tools: LocalTool) = ToolRegistry(listOf(LocalToolSource(tools.toSet())))
