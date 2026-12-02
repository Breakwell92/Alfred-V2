package co.dbdigital.alfred.tools.local.time

import co.dbdigital.alfred.tools.LocalTool
import co.dbdigital.alfred.tools.ToolDefinition
import co.dbdigital.alfred.tools.ToolResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Clock
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject

class GetCurrentTimeTool @Inject constructor(private val clock: Clock) : LocalTool {
    override val definition = ToolDefinition(
        name = "get_current_time",
        description = "Get the current date, time and time zone on the user's device.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { })
        },
    )

    override suspend fun call(args: JsonObject): ToolResult {
        val now = ZonedDateTime.now(clock)
        val text = "${now.zone.id}: ${now.format(DateTimeFormatter.ofPattern("EEEE yyyy-MM-dd HH:mm:ss"))}"
        return ToolResult(listOf(text))
    }
}
