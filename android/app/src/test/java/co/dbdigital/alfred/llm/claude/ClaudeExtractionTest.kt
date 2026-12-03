package co.dbdigital.alfred.llm.claude

import co.dbdigital.alfred.memory.ExtractionFailed
import com.anthropic.core.jsonMapper
import com.anthropic.models.messages.Message as SdkMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeExtractionTest {
    private val mapper = jsonMapper()

    private fun sdkMessage(stopReason: String, text: String = """{\"facts\": []}"""): SdkMessage = mapper.readValue(
        """
        {"id":"msg_1","type":"message","role":"assistant","model":"claude-haiku-5-5",
         "content":[{"type":"text","text":"$text","citations":null}],
         "stop_reason":"$stopReason","stop_sequence":null,
         "usage":{"input_tokens":10,"output_tokens":5}}
        """.trimIndent(),
        SdkMessage::class.java,
    )

    @Test fun paramsUseHaikuWithJsonSchemaOutput() {
        val json = mapper.valueToTree<com.fasterxml.jackson.databind.JsonNode>(
            ClaudeExtraction.buildParams("rules", "facts and transcript")._body(),
        )
        assertEquals("claude-haiku-5-5", json["model"].asText())
        assertEquals(4096, json["max_tokens"].asInt())
        assertEquals("low", json["output_config"]["effort"].asText())
        assertFalse(json.has("temperature"))
        assertFalse(json.has("thinking"))
        assertEquals("rules", json["system"].asText())
        assertEquals("facts and transcript", json["messages"][0]["content"].asText())

        val format = json["output_config"]["format"]
        assertEquals("json_schema", format["type"].asText())
        val schema = format["schema"]
        assertEquals(listOf("facts"), schema["required"].map { it.asText() })
        assertFalse(schema["additionalProperties"].asBoolean())
        val item = schema["properties"]["facts"]["items"]
        assertEquals(listOf("key", "value"), item["required"].map { it.asText() })
        assertTrue(item["properties"].has("person"))
        assertFalse(item["additionalProperties"].asBoolean())
    }

    @Test fun replyTextReadsTextOnEndTurn() {
        assertEquals("""{"facts": []}""", ClaudeExtraction.replyText(sdkMessage("end_turn")))
    }

    @Test fun refusalAndMaxTokensFail() {
        assertThrows(ExtractionFailed::class.java) { ClaudeExtraction.replyText(sdkMessage("refusal")) }
        assertThrows(ExtractionFailed::class.java) { ClaudeExtraction.replyText(sdkMessage("max_tokens")) }
    }
}
