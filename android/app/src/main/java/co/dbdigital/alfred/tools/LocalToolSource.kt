package co.dbdigital.alfred.tools

import kotlinx.serialization.json.JsonObject
import javax.inject.Inject

class LocalToolSource @Inject constructor(
    tools: Set<@JvmSuppressWildcards LocalTool>,
) : ToolSource {
    override val id = "local"
    private val byName = tools.associateBy { it.definition.name }

    override suspend fun listTools(): List<ToolDefinition> = byName.values.map { it.definition }

    override suspend fun callTool(name: String, args: JsonObject): ToolResult =
        byName[name]?.call(args) ?: ToolResult(listOf("Unknown tool: $name"), isError = true)

    override suspend fun prepare(name: String, args: JsonObject): Prepared =
        (byName[name] as? ConfirmableTool)?.prepare(args) ?: Prepared.Refused("That can't be confirmed.")
}
