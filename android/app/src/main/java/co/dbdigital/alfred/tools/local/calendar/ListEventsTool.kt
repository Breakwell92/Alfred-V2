package co.dbdigital.alfred.tools.local.calendar

import co.dbdigital.alfred.tools.LocalTool
import co.dbdigital.alfred.tools.ToolDefinition
import co.dbdigital.alfred.tools.ToolResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.time.Clock
import javax.inject.Inject

class ListEventsTool @Inject constructor(
    private val gateway: CalendarGateway,
    private val clock: Clock,
) : LocalTool {
    override val definition = ToolDefinition(
        name = "list_events",
        description = "List calendar events between two local date-times, in the phone's time zone. " +
            "Returns one line per event.",
        inputSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("start") {
                    put("type", "string")
                    put("description", "Start of the range, local date-time like 2026-12-04T00:00.")
                }
                putJsonObject("end") {
                    put("type", "string")
                    put("description", "End of the range, local date-time like 2026-12-05T00:00.")
                }
            }
            put("required", buildJsonArray { add(JsonPrimitive("start")); add(JsonPrimitive("end")) })
        },
    )

    override suspend fun call(args: JsonObject): ToolResult {
        val zone = clock.zone
        val start = requiredString(args, "start").mapCatching { parseLocalDateTime(it, zone).getOrThrow() }
            .getOrElse { return errorResult(it.message ?: "Invalid start.") }
        val end = requiredString(args, "end").mapCatching { parseLocalDateTime(it, zone).getOrThrow() }
            .getOrElse { return errorResult(it.message ?: "Invalid end.") }
        if (!end.isAfter(start)) return errorResult("The end time must be after the start.")
        val events = try {
            gateway.instances(start.toInstant(), end.toInstant())
        } catch (e: SecurityException) {
            return permissionError()
        }
        if (events.isEmpty()) return ToolResult(listOf("No events."))
        return ToolResult(listOf(events.joinToString("\n") { formatEvent(it) }))
    }

    private fun formatEvent(e: EventInstance): String {
        val day = e.start.format(DAY_FORMAT)
        val loc = e.location?.takeIf { it.isNotBlank() }?.let { " @ ${it.trim()}" }.orEmpty()
        return if (e.allDay) "$day (all day) ${e.title}$loc"
        else "$day ${e.start.format(TIME_FORMAT)}–${e.end.format(TIME_FORMAT)} ${e.title}$loc"
    }
}
