package co.dbdigital.alfred.tools

import android.util.Log
import kotlinx.serialization.json.JsonObject

class ToolRegistry(private val sources: List<ToolSource>) {
    /** [sourceName] is the tool's name on its source, which differs from the exposed name when renamed. */
    private data class Entry(val definition: ToolDefinition, val source: ToolSource, val sourceName: String)

    private suspend fun entries(): Map<String, Entry> {
        val map = LinkedHashMap<String, Entry>()
        for (source in sources) {
            for (def in source.listTools()) {
                val name = when {
                    !map.containsKey(def.name) -> def.name
                    // The server's tools give way to local ones but stay reachable under a prefix.
                    source.id == SERVER_SOURCE_ID -> "${SERVER_SOURCE_ID}_${def.name}"
                    else -> null
                }
                if (name == null || map.containsKey(name)) {
                    Log.w(TAG, "Tool name clash '${def.name}': keeping first source, ignoring '${source.id}'")
                    continue
                }
                if (name != def.name) Log.i(TAG, "Tool name clash '${def.name}': exposing '${source.id}' tool as '$name'")
                map[name] = Entry(def.copy(name = name), source, def.name)
            }
        }
        return map
    }

    suspend fun tools(): List<ToolDefinition> = entries().values.map { it.definition }.filterNot { it.hidden }

    /** Runs a tool that needs no confirmation. A confirmable tool is refused here: it only runs via [callConfirmed]. */
    suspend fun call(name: String, args: JsonObject): ToolResult {
        val entry = entries()[name] ?: return ToolResult(listOf("Unknown tool: $name"), isError = true)
        if (entry.definition.requiresConfirmation) {
            Log.w(TAG, "Refused unconfirmed call to $name")
            return ToolResult(listOf(NEEDS_CONFIRMATION), isError = true)
        }
        return entry.source.callTool(entry.sourceName, args)
    }

    /** Runs a tool after Dan said yes to its read-back. Only [ToolLoop]'s confirmation path calls this. */
    suspend fun callConfirmed(name: String, args: JsonObject): ToolResult {
        val entry = entries()[name] ?: return ToolResult(listOf("Unknown tool: $name"), isError = true)
        return entry.source.callTool(entry.sourceName, args)
    }

    suspend fun prepare(name: String, args: JsonObject): Prepared {
        val entry = entries()[name] ?: return Prepared.Refused("Unknown tool: $name")
        return entry.source.prepare(entry.sourceName, args)
    }

    private companion object {
        const val TAG = "Alfred/Tools"
        const val SERVER_SOURCE_ID = "server"
        const val NEEDS_CONFIRMATION = "That needs Dan's yes first, so it wasn't run."
    }
}
