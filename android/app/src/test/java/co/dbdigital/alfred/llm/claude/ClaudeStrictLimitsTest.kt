package co.dbdigital.alfred.llm.claude

import android.content.Intent
import co.dbdigital.alfred.assistant.ActivityStarter
import co.dbdigital.alfred.data.Effort
import co.dbdigital.alfred.llm.Conversation
import co.dbdigital.alfred.llm.LlmTool
import co.dbdigital.alfred.llm.Message
import co.dbdigital.alfred.llm.Part
import co.dbdigital.alfred.llm.Role
import co.dbdigital.alfred.tools.local.alarm.SetAlarmTool
import co.dbdigital.alfred.tools.local.alarm.ShowAlarmsTool
import co.dbdigital.alfred.tools.local.calendar.CalendarGateway
import co.dbdigital.alfred.tools.local.calendar.CalendarInfo
import co.dbdigital.alfred.tools.local.calendar.CreateEventTool
import co.dbdigital.alfred.tools.local.calendar.EventInstance
import co.dbdigital.alfred.tools.local.calendar.ListEventsTool
import co.dbdigital.alfred.tools.local.calendar.NewEvent
import co.dbdigital.alfred.tools.local.time.GetCurrentTimeTool
import com.anthropic.core.jsonMapper
import com.fasterxml.jackson.databind.JsonNode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/** Claude rejects a request with more than 20 strict tools or more than 24 optional parameters across them. */
class ClaudeStrictLimitsTest {
    private val mapper = jsonMapper()

    private object NoStarter : ActivityStarter {
        override fun start(intent: Intent) = true
    }

    private object NoCalendar : CalendarGateway {
        override suspend fun calendars(): List<CalendarInfo> = emptyList()
        override suspend fun instances(from: Instant, to: Instant): List<EventInstance> = emptyList()
        override suspend fun insert(e: NewEvent): Long = 1
    }

    private val clock = Clock.fixed(Instant.parse("2026-12-02T10:00:00Z"), ZoneId.of("Europe/London"))

    private fun localTools(): List<LlmTool> = listOf(
        GetCurrentTimeTool(clock),
        SetAlarmTool(NoStarter) { Intent() },
        ShowAlarmsTool(NoStarter) { Intent() },
        ListEventsTool(NoCalendar, clock),
        CreateEventTool(NoCalendar, clock) { null },
    ).map { LlmTool(it.definition.name, it.definition.description, it.definition.inputSchema) }

    /** Recorded `tools/list` result of the M4 server (server/tests, all 23 tools). */
    private fun serverTools(): List<LlmTool> {
        val text = javaClass.classLoader!!.getResource("m4_server_tools_list.json")!!.readText()
        return Json.parseToJsonElement(text).jsonObject["tools"]!!.jsonArray.map {
            val t = it.jsonObject
            LlmTool(t["name"]!!.jsonPrimitive.content, t["description"]!!.jsonPrimitive.content, t["inputSchema"]!!.jsonObject)
        }
    }

    private fun sentTools(tools: List<LlmTool>): List<JsonNode> {
        val conv = Conversation("s", "", listOf(Message(Role.USER, listOf(Part.Text("hi")))), tools)
        val body: JsonNode = mapper.valueToTree(ClaudeMapping.buildParams(conv, "claude-opus-5-5", Effort.MEDIUM)._body())
        return body["tools"].toList()
    }

    private fun isStrict(tool: JsonNode) = tool["strict"]?.asBoolean(false) ?: false

    private fun optionalCount(tool: JsonNode): Int {
        val props = tool["input_schema"]["properties"]?.fieldNames()?.asSequence()?.toSet() ?: emptySet()
        val required = tool["input_schema"]["required"]?.map { it.asText() }?.toSet() ?: emptySet()
        return (props - required).size
    }

    @Test fun m4Tools_withinLimits() {
        val tools = sentTools(localTools() + serverTools())
        val strict = tools.filter(::isStrict)
        val optional = strict.sumOf(::optionalCount)
        println("M4 tools sent=${tools.size} strict=${strict.size} optionalAcrossStrict=$optional")

        assertEquals(28, localTools().size + serverTools().size)
        assertFalse("ping must not be sent", tools.any { it["name"].asText() == "ping" })
        assertTrue("strict tools ${strict.size} > 20", strict.size <= 20)
        assertTrue("optional params across strict tools $optional > 24", optional <= 24)
        for (noArg in listOf("list_lists", "list_people", "list_facts", "show_alarms", "get_current_time")) {
            val tool = tools.single { it["name"].asText() == noArg }
            assertFalse("$noArg has no parameters, so it must not be strict", isStrict(tool))
        }
    }

    @Test fun addReminder_staysStrict() {
        val tools = sentTools(localTools() + serverTools())
        for (write in listOf("add_reminder", "cancel_reminder", "snooze_reminder", "remember_fact", "add_person", "set_alarm", "create_event")) {
            assertTrue("$write should stay strict", isStrict(tools.single { it["name"].asText() == write }))
        }
    }

    @Test fun readOnlyToolsLoseStrictFirst() {
        // Reads with few optionals and a write with many: the reads still go first.
        val tools = listOf(toolWithOptionals("add_big", 12)) +
            (1..10).map { toolWithOptionals("list_$it", 1) } +
            listOf("recall_x", "find_x", "upcoming_x").map { toolWithOptionals(it, 1) } +
            (1..9).map { toolWithOptionals("write_$it", 1) }
        // 23 strict candidates, 12 + 22 = 34 optionals: over both limits.
        val strict = sentTools(tools).filter(::isStrict).map { it["name"].asText() }
        // Dropping stops as soon as the limits hold: 10 reads go (optionals 34 -> 24), no write does.
        assertTrue(strict.size <= 20)
        assertTrue("add_big has the most optionals but is a write, so it stays strict", "add_big" in strict)
        assertTrue((1..10).none { "list_$it" in strict })
        assertTrue((1..9).all { "write_$it" in strict })
    }

    @Test fun readPrefixIsReadOnly() {
        // read_email has more optionals than send_email, but only the read may lose strict first.
        val tools = listOf(toolWithOptionals("send_email", 2), toolWithOptionals("read_email", 1)) +
            (1..19).map { toolWithOptionals("write_$it", 1) }
        // 21 strict candidates: one must go, and it is the read.
        val strict = sentTools(tools).filter(::isStrict).map { it["name"].asText() }
        assertFalse("read_email" in strict)
        assertTrue("send_email" in strict)
    }

    private fun toolWithOptionals(name: String, optional: Int): LlmTool = LlmTool(
        name,
        "test",
        buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("id") { put("type", "string") }
                repeat(optional) { i -> putJsonObject("opt$i") { put("type", "string") } }
            }
            put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("id")) })
        },
    )

    @Test fun guardDropsStrictFromMostOptionalToolsFirst() {
        // 22 tools: two with 10 optionals each, twenty with one each = 40 optionals, 22 strict.
        val tools = listOf(toolWithOptionals("big_a", 10), toolWithOptionals("big_b", 10)) +
            (1..20).map { toolWithOptionals("small_$it", 1) }
        val sent = sentTools(tools)
        val strict = sent.filter(::isStrict)

        assertEquals(22, sent.size)
        assertTrue(strict.size <= 20)
        assertTrue(strict.sumOf(::optionalCount) <= 24)
        assertFalse(isStrict(sent.single { it["name"].asText() == "big_a" }))
        assertFalse(isStrict(sent.single { it["name"].asText() == "big_b" }))
        assertEquals(20, strict.size)
    }

    @Test fun noArgSchemaIsDetected() {
        val noArg: JsonObject = buildJsonObject { put("type", "object"); putJsonObject("properties") { } }
        val sent = sentTools(listOf(LlmTool("x", "d", noArg)))
        assertFalse(isStrict(sent.single()))
    }
}
