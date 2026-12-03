package co.dbdigital.alfred.llm.claude

import co.dbdigital.alfred.data.Effort
import co.dbdigital.alfred.llm.Conversation
import co.dbdigital.alfred.llm.LlmTool
import co.dbdigital.alfred.llm.Message
import co.dbdigital.alfred.llm.Part
import co.dbdigital.alfred.llm.Role
import co.dbdigital.alfred.llm.StopReason
import com.anthropic.core.jsonMapper
import com.fasterxml.jackson.databind.JsonNode
import com.anthropic.models.messages.MessageCreateParams
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.anthropic.models.messages.Message as SdkMessage

class ClaudeMappingTest {
    private val mapper = jsonMapper()

    private fun body(params: MessageCreateParams): JsonNode = mapper.valueToTree(params._body())

    private val schema = Json.parseToJsonElement(
        """{"type":"object","properties":{"zone":{"type":"string"}},"required":["zone"]}""",
    ).jsonObject

    private fun sdkMessage(stopReason: String, content: String = """[{"type":"text","text":"Hi","citations":null}]"""): SdkMessage =
        mapper.readValue(
            """
            {"id":"msg_1","type":"message","role":"assistant","model":"claude-opus-5-5",
             "content":$content,
             "stop_reason":"$stopReason","stop_sequence":null,
             "usage":{"input_tokens":10,"output_tokens":5}}
            """.trimIndent(),
            SdkMessage::class.java,
        )

    @Test fun buildParamsMapsToolsAndRoles() {
        val conv = Conversation(
            system = "static",
            dynamicSystem = "dynamic",
            messages = listOf(
                Message(Role.USER, listOf(Part.Text("What's the time?"))),
                Message(Role.ASSISTANT, listOf(Part.ToolCall("toolu_1", "get_current_time", schema))),
                Message(Role.USER, listOf(Part.ToolResultPart("toolu_1", "boom", isError = true))),
            ),
            tools = listOf(LlmTool("get_current_time", "Gets the time", schema)),
        )

        val json = body(ClaudeMapping.buildParams(conv, "claude-opus-5-5", Effort.MEDIUM))

        val messages = json["messages"]
        assertEquals(3, messages.size())
        assertEquals("user", messages[0]["role"].asText())
        assertEquals("assistant", messages[1]["role"].asText())
        assertEquals("user", messages[2]["role"].asText())

        val toolUse = messages[1]["content"][0]
        assertEquals("tool_use", toolUse["type"].asText())
        assertEquals("toolu_1", toolUse["id"].asText())

        val toolResult = messages[2]["content"][0]
        assertEquals("tool_result", toolResult["type"].asText())
        assertEquals("toolu_1", toolResult["tool_use_id"].asText())
        assertTrue(toolResult["is_error"].asBoolean())

        val tool = json["tools"][0]
        assertEquals("get_current_time", tool["name"].asText())
        assertEquals("Gets the time", tool["description"].asText())
        assertTrue(tool["strict"].asBoolean())
        assertEquals("string", tool["input_schema"]["properties"]["zone"]["type"].asText())
        assertEquals("zone", tool["input_schema"]["required"][0].asText())
        assertFalse(tool["input_schema"]["additionalProperties"].asBoolean(true))

        assertEquals("claude-opus-5-5", json["model"].asText())
        assertEquals(4096, json["max_tokens"].asInt())
        assertEquals("medium", json["output_config"]["effort"].asText())
        assertFalse(json.has("tool_choice"))
        assertFalse(json.has("thinking"))
        assertFalse(json.has("temperature"))
    }

    /**
     * Strict mode makes Claude write properties in schema order. The server lists them alphabetically, so a required
     * `name` after an optional `birthday` meant the birthday could never be filled in once the name was written.
     */
    @Test fun buildParamsPutsRequiredPropertiesFirst() {
        val personSchema = Json.parseToJsonElement(
            """{"type":"object","properties":{
                "birthday":{"type":["string","null"]},"name":{"type":"string"},
                "notes":{"type":["string","null"]},"when":{"type":"string"}},
               "required":["when","name"]}""",
        ).jsonObject
        val conv = Conversation("static", "", listOf(Message(Role.USER, listOf(Part.Text("hi")))),
            listOf(LlmTool("add_person", "Adds a person", personSchema)))

        val props = body(ClaudeMapping.buildParams(conv, "claude-opus-5-5", Effort.MEDIUM))["tools"][0]["input_schema"]["properties"]

        assertEquals(listOf("when", "name", "birthday", "notes"), props.fieldNames().asSequence().toList())
        assertEquals("string", props["birthday"]["type"][0].asText())
    }

    @Test fun buildParamsReplaysPayloadVerbatim() {
        val sdk = sdkMessage(
            "tool_use",
            """
            [{"type":"thinking","thinking":"Need the clock.","signature":"sig-abc123"},
             {"type":"tool_use","id":"toolu_9","name":"get_current_time","input":{"zone":"Europe/London"}}]
            """.trimIndent(),
        )
        val reply = ClaudeMapping.toReply(sdk)
        assertEquals(StopReason.TOOL_USE, reply.stopReason)
        assertEquals("toolu_9", reply.toolCalls.single().id)
        assertEquals("Europe/London", reply.toolCalls.single().input["zone"].toString().trim('"'))

        val conv = Conversation(
            system = "static",
            dynamicSystem = "dynamic",
            messages = listOf(
                Message(Role.USER, listOf(Part.Text("Time?"))),
                reply.message,
                Message(Role.USER, listOf(Part.ToolResultPart("toolu_9", "12:00", isError = false))),
            ),
            tools = emptyList(),
        )
        val assistant = body(ClaudeMapping.buildParams(conv, "claude-opus-5-5", Effort.LOW))["messages"][1]
        assertEquals("assistant", assistant["role"].asText())
        val thinking = assistant["content"][0]
        assertEquals("thinking", thinking["type"].asText())
        assertEquals("Need the clock.", thinking["thinking"].asText())
        assertEquals("sig-abc123", thinking["signature"].asText())
        assertEquals("tool_use", assistant["content"][1]["type"].asText())
        assertEquals("toolu_9", assistant["content"][1]["id"].asText())
    }

    @Test fun buildParamsSystemHasStaticThenDynamic() {
        val conv = Conversation("static prompt", "The time is 12:00.", listOf(Message(Role.USER, listOf(Part.Text("Hi")))), emptyList())

        val system = body(ClaudeMapping.buildParams(conv, "claude-opus-5-5", Effort.LOW))["system"]

        assertEquals(2, system.size())
        assertEquals("static prompt", system[0]["text"].asText())
        assertEquals("ephemeral", system[0]["cache_control"]["type"].asText())
        assertEquals("The time is 12:00.", system[1]["text"].asText())
        assertFalse(system[1].has("cache_control"))
    }

    @Test fun buildParamsRequestsRefusalFallback() {
        val conv = Conversation("s", "d", listOf(Message(Role.USER, listOf(Part.Text("Hi")))), emptyList())
        val params = ClaudeMapping.buildParams(conv, "claude-opus-5-5", Effort.LOW)

        assertEquals("default", body(params)["fallbacks"].asText())
        assertEquals(listOf("server-side-fallback-2026-07-01"), params._additionalHeaders().values("anthropic-beta"))
    }

    @Test fun toReplyMapsStopReasons() {
        assertEquals(StopReason.END_TURN, ClaudeMapping.toReply(sdkMessage("end_turn")).stopReason)
        assertEquals(StopReason.TOOL_USE, ClaudeMapping.toReply(sdkMessage("tool_use")).stopReason)
        assertEquals(StopReason.REFUSAL, ClaudeMapping.toReply(sdkMessage("refusal")).stopReason)
        assertEquals(StopReason.MAX_TOKENS, ClaudeMapping.toReply(sdkMessage("max_tokens")).stopReason)

        val reply = ClaudeMapping.toReply(sdkMessage("end_turn"))
        assertEquals("Hi", reply.text)
        assertEquals(Role.ASSISTANT, reply.message.role)
    }
}
