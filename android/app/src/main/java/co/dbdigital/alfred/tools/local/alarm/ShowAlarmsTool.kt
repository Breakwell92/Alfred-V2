package co.dbdigital.alfred.tools.local.alarm

import android.content.Intent
import co.dbdigital.alfred.assistant.ActivityStarter
import co.dbdigital.alfred.tools.LocalTool
import co.dbdigital.alfred.tools.ToolDefinition
import co.dbdigital.alfred.tools.ToolResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject

class ShowAlarmsTool internal constructor(
    private val starter: ActivityStarter,
    private val intentFactory: () -> Intent,
) : LocalTool {
    @Inject constructor(starter: ActivityStarter) : this(starter, ::showAlarmsIntent)

    override val definition = ToolDefinition(
        name = "show_alarms",
        description = "Opens the clock app's alarm list on screen.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { })
        },
    )

    override suspend fun call(args: JsonObject): ToolResult =
        if (starter.start(intentFactory())) ToolResult(listOf("Opened the alarm list."))
        else ToolResult(listOf("Couldn't open the clock app."), isError = true)
}
