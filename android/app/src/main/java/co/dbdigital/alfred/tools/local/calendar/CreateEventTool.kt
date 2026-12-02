package co.dbdigital.alfred.tools.local.calendar

import co.dbdigital.alfred.data.SettingsRepository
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

class CreateEventTool internal constructor(
    private val gateway: CalendarGateway,
    private val clock: Clock,
    private val defaultCalendarId: suspend () -> Long?,
) : LocalTool {
    @Inject constructor(gateway: CalendarGateway, clock: Clock, settings: SettingsRepository) :
        this(gateway, clock, { settings.current().defaultCalendarId })

    override val definition = ToolDefinition(
        name = "create_event",
        description = "Add an event to the user's calendar. Times are local date-times in the phone's " +
            "time zone. If neither end nor durationMinutes is given the event lasts 60 minutes. " +
            "If both are given, end is used.",
        inputSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("title") { put("type", "string"); put("description", "Event title.") }
                putJsonObject("start") {
                    put("type", "string")
                    put("description", "Start, local date-time like 2026-12-04T13:00.")
                }
                putJsonObject("end") {
                    put("type", "string")
                    put("description", "Optional end, local date-time like 2026-12-04T14:00.")
                }
                putJsonObject("durationMinutes") {
                    put("type", "integer")
                    put("description", "Optional duration in minutes, 1 to 1440. Ignored if end is given.")
                }
                putJsonObject("location") { put("type", "string"); put("description", "Optional location.") }
                putJsonObject("notes") { put("type", "string"); put("description", "Optional notes.") }
            }
            put("required", buildJsonArray { add(JsonPrimitive("title")); add(JsonPrimitive("start")) })
        },
    )

    override suspend fun call(args: JsonObject): ToolResult {
        val zone = clock.zone
        val title = requiredString(args, "title").getOrElse { return errorResult(it.message ?: "Invalid title.") }
        val start = requiredString(args, "start").mapCatching { parseLocalDateTime(it, zone).getOrThrow() }
            .getOrElse { return errorResult(it.message ?: "Invalid start.") }
        val endStr = stringArg(args, "end").getOrElse { return errorResult(it.message ?: "Invalid end.") }
        val duration = optionalInt(args, "durationMinutes").getOrElse { return errorResult(it.message ?: "Invalid duration.") }
        val location = stringArg(args, "location").getOrElse { return errorResult(it.message ?: "Invalid location.") }
        val notes = stringArg(args, "notes").getOrElse { return errorResult(it.message ?: "Invalid notes.") }

        val end = if (endStr != null) {
            parseLocalDateTime(endStr, zone).getOrElse { return errorResult(it.message ?: "Invalid end.") }
        } else {
            if (duration != null && duration !in 1..1440) return errorResult("durationMinutes must be 1–1440")
            start.plusMinutes((duration ?: 60).toLong())
        }
        if (!end.isAfter(start)) return errorResult("The end time must be after the start.")

        try {
            val cal = pickDefaultCalendar(gateway.calendars(), defaultCalendarId())
                ?: return errorResult("I can't find a calendar I can add to.")
            gateway.insert(NewEvent(cal.id, title, start, end, location, notes))
        } catch (e: SecurityException) {
            return permissionError()
        }
        return ToolResult(
            listOf("Added $title, ${start.format(DAY_FORMAT)} ${start.format(TIME_FORMAT)}–${end.format(TIME_FORMAT)}"),
        )
    }
}
