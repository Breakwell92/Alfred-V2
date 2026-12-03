package co.dbdigital.alfred.llm.claude

import android.content.Intent
import co.dbdigital.alfred.assistant.ActivityStarter
import co.dbdigital.alfred.contacts.ContactsReader
import co.dbdigital.alfred.contacts.LivePeople
import co.dbdigital.alfred.contacts.PhoneContact
import co.dbdigital.alfred.data.Effort
import co.dbdigital.alfred.llm.Conversation
import co.dbdigital.alfred.llm.LlmTool
import co.dbdigital.alfred.llm.Message
import co.dbdigital.alfred.llm.Part
import co.dbdigital.alfred.llm.Role
import co.dbdigital.alfred.remote.sanitiseToolSchema
import co.dbdigital.alfred.sms.SendOutcome
import co.dbdigital.alfred.sms.Sms
import co.dbdigital.alfred.sms.SmsReader
import co.dbdigital.alfred.sms.SmsSender
import co.dbdigital.alfred.tools.LocalToolSource
import co.dbdigital.alfred.tools.ToolDefinition
import co.dbdigital.alfred.tools.ToolRegistry
import co.dbdigital.alfred.tools.ToolResult
import co.dbdigital.alfred.tools.ToolSource
import co.dbdigital.alfred.tools.local.alarm.SetAlarmTool
import co.dbdigital.alfred.tools.local.alarm.ShowAlarmsTool
import co.dbdigital.alfred.tools.local.calendar.CalendarGateway
import co.dbdigital.alfred.tools.local.calendar.CalendarInfo
import co.dbdigital.alfred.tools.local.calendar.CreateEventTool
import co.dbdigital.alfred.tools.local.calendar.EventInstance
import co.dbdigital.alfred.tools.local.calendar.ListEventsTool
import co.dbdigital.alfred.tools.local.calendar.NewEvent
import co.dbdigital.alfred.tools.local.contacts.FindContactTool
import co.dbdigital.alfred.tools.local.sms.ReadTextsTool
import co.dbdigital.alfred.tools.local.sms.SendTextTool
import co.dbdigital.alfred.tools.local.time.GetCurrentTimeTool
import com.anthropic.core.jsonMapper
import com.fasterxml.jackson.databind.JsonNode
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.booleanOrNull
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

    private object NoContacts : ContactsReader {
        override suspend fun all(): List<PhoneContact> = emptyList()
    }

    private object NoTexts : SmsReader, SmsSender {
        override suspend fun inbox(sinceMillis: Long, limit: Int): List<Sms> = emptyList()
        override suspend fun send(number: String, text: String): SendOutcome = SendOutcome.NotAllowed
    }

    private val noPeople = LivePeople { emptyList() }

    private val clock = Clock.fixed(Instant.parse("2026-12-02T10:00:00Z"), ZoneId.of("Europe/London"))

    /** Every local tool the app registers (di/ToolsModule), M5's contacts and SMS tools included. */
    private val localSource = LocalToolSource(
        setOf(
            GetCurrentTimeTool(clock),
            SetAlarmTool(NoStarter) { Intent() },
            ShowAlarmsTool(NoStarter) { Intent() },
            ListEventsTool(NoCalendar, clock),
            CreateEventTool(NoCalendar, clock) { null },
            FindContactTool(NoContacts, noPeople),
            ReadTextsTool(NoTexts, NoContacts, noPeople, clock),
            SendTextTool(NoTexts, NoContacts, noPeople, NoStarter),
        ),
    )

    /**
     * Recorded `tools/list` result of the M5 server (all 28 tools, from a scratch server), read the way
     * HttpMcpClient reads it: schemas sanitised and the `_meta` markers applied.
     */
    private val serverSource = object : ToolSource {
        override val id = "server"
        override suspend fun listTools(): List<ToolDefinition> {
            val text = javaClass.classLoader!!.getResource("m5_server_tools_list.json")!!.readText()
            return Json.parseToJsonElement(text).jsonObject["tools"]!!.jsonArray.map {
                val t = it.jsonObject
                val meta = t["_meta"]?.jsonObject
                ToolDefinition(
                    name = t["name"]!!.jsonPrimitive.content,
                    description = t["description"]!!.jsonPrimitive.content,
                    inputSchema = sanitiseToolSchema(t["inputSchema"]!!.jsonObject),
                    requiresConfirmation = meta?.get("alfred/requiresConfirmation")?.jsonPrimitive?.booleanOrNull ?: false,
                    hidden = meta?.get("alfred/hidden")?.jsonPrimitive?.booleanOrNull ?: false,
                )
            }
        }
        override suspend fun callTool(name: String, args: JsonObject) = ToolResult(emptyList())
    }

    private fun definitionCount(): Int = runBlocking { localSource.listTools().size + serverSource.listTools().size }

    /** What Claude is offered: the registry's tools (hidden ones filtered out), as ToolLoop maps them. */
    private fun offeredTools(): List<LlmTool> = runBlocking {
        ToolRegistry(listOf(localSource, serverSource)).tools().map { LlmTool(it.name, it.description, it.inputSchema) }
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

    @Test fun m5Tools_withinLimits() {
        val tools = sentTools(offeredTools())
        val strict = tools.filter(::isStrict)
        val optional = strict.sumOf(::optionalCount)
        println("M5 tools sent=${tools.size} strict=${strict.size} optionalAcrossStrict=$optional")

        assertEquals(36, definitionCount())
        assertEquals(35, offeredTools().size)
        assertFalse("ping must not be sent", tools.any { it["name"].asText() == "ping" })
        assertFalse("hidden preview_email must not be sent", tools.any { it["name"].asText() == "preview_email" })
        assertTrue("strict tools ${strict.size} > 20", strict.size <= 20)
        assertTrue("optional params across strict tools $optional > 24", optional <= 24)
        for (noArg in listOf("list_lists", "list_people", "list_facts", "show_alarms", "get_current_time")) {
            val tool = tools.single { it["name"].asText() == noArg }
            assertFalse("$noArg has no parameters, so it must not be strict", isStrict(tool))
        }
    }

    @Test fun addReminder_staysStrict() {
        val tools = sentTools(offeredTools())
        val writes = listOf(
            "add_reminder", "cancel_reminder", "snooze_reminder", "remember_fact", "add_person", "set_alarm", "create_event",
            "send_text", "send_email", "reply_email",
        )
        for (write in writes) {
            assertTrue("$write should stay strict", isStrict(tools.single { it["name"].asText() == write }))
        }
    }

    /** Claude rejected the real M5 set as "compiled grammar is too large": the provider steps the strict budget down. */
    @Test fun smallerStrictBudgetsKeepSendsStrict() {
        for (budget in listOf(12, 6)) {
            val conv = Conversation("s", "", listOf(Message(Role.USER, listOf(Part.Text("hi")))), offeredTools())
            val body: JsonNode = mapper.valueToTree(ClaudeMapping.buildParams(conv, "claude-opus-5-5", Effort.MEDIUM, budget)._body())
            val tools = body["tools"].toList()
            assertTrue("budget $budget", tools.count(::isStrict) <= budget)
            for (send in listOf("send_text", "send_email", "reply_email")) {
                assertTrue("$send should stay strict at budget $budget", isStrict(tools.single { it["name"].asText() == send }))
            }
        }
    }

    @Test fun strictBudgetStepsDownToNone() {
        assertEquals(12, ClaudeProvider.nextStrictBudget(20))
        assertEquals(6, ClaudeProvider.nextStrictBudget(12))
        assertEquals(0, ClaudeProvider.nextStrictBudget(6))
        assertEquals(null, ClaudeProvider.nextStrictBudget(0))
        assertFalse(ClaudeProvider.isGrammarTooLarge(IllegalStateException("grammar is too large")))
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
