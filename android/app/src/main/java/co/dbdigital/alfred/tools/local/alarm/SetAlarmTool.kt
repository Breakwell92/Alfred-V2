package co.dbdigital.alfred.tools.local.alarm

import android.content.Intent
import co.dbdigital.alfred.assistant.ActivityStarter
import co.dbdigital.alfred.tools.LocalTool
import co.dbdigital.alfred.tools.ToolDefinition
import co.dbdigital.alfred.tools.ToolResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.format.TextStyle
import java.util.Locale
import javax.inject.Inject

class SetAlarmTool internal constructor(
    private val starter: ActivityStarter,
    private val intentFactory: (AlarmRequest) -> Intent,
) : LocalTool {
    @Inject constructor(starter: ActivityStarter) : this(starter, { it.toIntent() })

    override val definition = ToolDefinition(
        name = "set_alarm",
        description = "Set an alarm in the phone's clock app. Optionally give a label and " +
            "repeat days. This only creates alarms. Alfred cannot list, change or cancel existing alarms.",
        inputSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("hour") {
                    put("type", "integer")
                    put("description", "Hour in 24-hour time, 0–23.")
                }
                putJsonObject("minute") {
                    put("type", "integer")
                    put("description", "Minute, 0–59.")
                }
                putJsonObject("label") {
                    put("type", "string")
                    put("description", "Optional alarm label.")
                }
                putJsonObject("days") {
                    put("type", "array")
                    put("description", "Optional repeat days. Omit for a one-off alarm.")
                    putJsonObject("items") {
                        put("type", "string")
                        putJsonArray("enum") {
                            listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun").forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                        }
                    }
                }
            }
            put("required", buildJsonArray {
                add(kotlinx.serialization.json.JsonPrimitive("hour"))
                add(kotlinx.serialization.json.JsonPrimitive("minute"))
            })
        },
    )

    override suspend fun call(args: JsonObject): ToolResult {
        val req = parseAlarmArgs(args).getOrElse {
            return ToolResult(listOf(it.message ?: "Invalid alarm arguments."), isError = true)
        }
        if (!starter.start(intentFactory(req))) {
            return ToolResult(listOf("Couldn't open the clock app."), isError = true)
        }
        val sb = StringBuilder("Alarm set for %02d:%02d".format(req.hour, req.minute))
        req.label?.let { sb.append(" ($it)") }
        if (req.days.isNotEmpty()) {
            sb.append(" on ").append(req.days.joinToString(", ") { it.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) })
        }
        return ToolResult(listOf(sb.toString()))
    }
}
