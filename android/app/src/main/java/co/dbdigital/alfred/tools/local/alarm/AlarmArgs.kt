package co.dbdigital.alfred.tools.local.alarm

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.time.DayOfWeek

data class AlarmRequest(
    val hour: Int,
    val minute: Int,
    val label: String?,
    val days: List<DayOfWeek>,
)

private val DAY_CODES = mapOf(
    "mon" to DayOfWeek.MONDAY,
    "tue" to DayOfWeek.TUESDAY,
    "wed" to DayOfWeek.WEDNESDAY,
    "thu" to DayOfWeek.THURSDAY,
    "fri" to DayOfWeek.FRIDAY,
    "sat" to DayOfWeek.SATURDAY,
    "sun" to DayOfWeek.SUNDAY,
)

private fun intArg(args: JsonObject, name: String, range: IntRange): Result<Int> {
    val el: JsonElement? = args[name]
    val v = (el as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
        ?: return Result.failure(IllegalArgumentException("$name is required and must be an integer"))
    if (v !in range) {
        return Result.failure(IllegalArgumentException("$name must be ${range.first}–${range.last}"))
    }
    return Result.success(v)
}

fun parseAlarmArgs(args: JsonObject): Result<AlarmRequest> {
    val hour = intArg(args, "hour", 0..23).getOrElse { return Result.failure(it) }
    val minute = intArg(args, "minute", 0..59).getOrElse { return Result.failure(it) }
    val labelEl = args["label"]
    val label = when (labelEl) {
        null, JsonNull -> null
        is JsonPrimitive -> labelEl.contentOrNull?.trim()?.ifEmpty { null }
        else -> return Result.failure(IllegalArgumentException("label must be a string"))
    }
    val daysEl = args["days"]
    val days = when (daysEl) {
        null, JsonNull -> emptyList()
        is JsonArray -> daysEl.map {
            val code = (it as? JsonPrimitive)?.contentOrNull?.lowercase()
            DAY_CODES[code]
                ?: return Result.failure(IllegalArgumentException("unknown day: ${code ?: it}"))
        }.distinct().sortedBy { it.value }
        else -> return Result.failure(IllegalArgumentException("days must be an array"))
    }
    return Result.success(AlarmRequest(hour, minute, label, days))
}
