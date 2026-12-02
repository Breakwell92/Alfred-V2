package co.dbdigital.alfred.tools

import android.util.Log
import kotlinx.serialization.json.JsonObject

class ToolRegistry(private val sources: List<ToolSource>) {
    private data class Entry(val definition: ToolDefinition, val source: ToolSource)

    private suspend fun entries(): Map<String, Entry> {
        val map = LinkedHashMap<String, Entry>()
        for (source in sources) {
            for (def in source.listTools()) {
                if (map.containsKey(def.name)) {
                    Log.w(TAG, "Tool name clash '${def.name}': keeping first source, ignoring '${source.id}'")
                } else {
                    map[def.name] = Entry(def, source)
                }
            }
        }
        return map
    }

    suspend fun tools(): List<ToolDefinition> = entries().values.map { it.definition }

    suspend fun call(name: String, args: JsonObject): ToolResult {
        val entry = entries()[name] ?: return ToolResult(listOf("Unknown tool: $name"), isError = true)
        return entry.source.callTool(name, args)
    }

    private companion object {
        const val TAG = "Alfred/Tools"
    }
}
