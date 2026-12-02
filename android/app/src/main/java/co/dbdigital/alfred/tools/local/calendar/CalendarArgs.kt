package co.dbdigital.alfred.tools.local.calendar

import co.dbdigital.alfred.tools.ToolResult
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

const val PERMISSION_MESSAGE = "I don't have calendar permission. Open the Alfred app to allow it."

fun permissionError() = ToolResult(listOf(PERMISSION_MESSAGE), isError = true)
fun errorResult(msg: String) = ToolResult(listOf(msg), isError = true)

/** Accepts local date-times such as "2026-12-04T13:00" or "2026-12-04T13:00:00"; rejects offsets. */
fun parseLocalDateTime(s: String, zone: ZoneId): Result<ZonedDateTime> = try {
    Result.success(ZonedDateTime.of(LocalDateTime.parse(s.trim()), zone))
} catch (e: DateTimeParseException) {
    Result.failure(IllegalArgumentException("Couldn't read \"$s\" as a local date and time like 2026-12-04T13:00."))
}

fun pickDefaultCalendar(cals: List<CalendarInfo>, settingId: Long?): CalendarInfo? {
    val writable = cals.filter { it.writable }
    return writable.firstOrNull { it.id == settingId }
        ?: writable.firstOrNull { it.accountType == "com.google" }
        ?: writable.firstOrNull()
}

internal fun stringArg(args: JsonObject, name: String): Result<String?> {
    return when (val el: JsonElement? = args[name]) {
        null, JsonNull -> Result.success(null)
        is JsonPrimitive ->
            if (el.isString) Result.success(el.contentOrNull?.trim()?.ifEmpty { null })
            else Result.failure(IllegalArgumentException("$name must be a string"))
        else -> Result.failure(IllegalArgumentException("$name must be a string"))
    }
}

internal fun requiredString(args: JsonObject, name: String): Result<String> {
    val v = stringArg(args, name).getOrElse { return Result.failure(it) }
        ?: return Result.failure(IllegalArgumentException("$name is required"))
    return Result.success(v)
}

internal fun optionalInt(args: JsonObject, name: String): Result<Int?> {
    val el = args[name]
    if (el == null || el == JsonNull) return Result.success(null)
    val v = (el as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
        ?: return Result.failure(IllegalArgumentException("$name must be an integer"))
    return Result.success(v)
}

internal val DAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM", Locale.UK)
internal val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.UK)
