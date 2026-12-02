package co.dbdigital.alfred.remote

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Makes a remote MCP tool schema acceptable to Claude's strict tool mode, which rejects
 * keywords the Rust server's schemars output carries. Recursively:
 * - drops `$schema` and `default`;
 * - collapses `"type": [T, "null"]` (either order) to `"type": T`.
 * Everything else, including `required`, is left as is. Optional fields stay optional
 * because they are absent from `required`; Claude simply omits them instead of sending null.
 */
fun sanitiseToolSchema(schema: JsonObject): JsonObject = sanitiseObject(schema)

private val DROPPED_KEYS = setOf("\$schema", "default")

private fun sanitiseObject(obj: JsonObject): JsonObject = JsonObject(
    obj.filterKeys { it !in DROPPED_KEYS }.mapValues { (key, value) ->
        if (key == "type" && value is JsonArray) collapseNullable(value) else sanitise(value)
    },
)

private fun sanitise(el: JsonElement): JsonElement = when (el) {
    is JsonObject -> sanitiseObject(el)
    is JsonArray -> JsonArray(el.map(::sanitise))
    else -> el
}

private fun collapseNullable(types: JsonArray): JsonElement {
    val nonNull = types.filterNot { it is JsonPrimitive && it.isString && it.content == "null" }
    return if (types.size == 2 && nonNull.size == 1) nonNull.single() else types
}
