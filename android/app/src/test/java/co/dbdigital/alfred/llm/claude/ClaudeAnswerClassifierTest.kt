package co.dbdigital.alfred.llm.claude

import co.dbdigital.alfred.assistant.confirm.Answer
import com.anthropic.core.jsonMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeAnswerClassifierTest {
    private val mapper = jsonMapper()

    @Test fun paramsUseHaikuWithAnswerSchema() {
        val json = mapper.valueToTree<com.fasterxml.jackson.databind.JsonNode>(
            ClaudeAnswerClassification.buildParams("hmm maybe")._body(),
        )
        assertEquals("claude-haiku-5-5", json["model"].asText())
        assertFalse(json.has("temperature"))
        val user = json["messages"][0]["content"].asText()
        assertTrue(user.contains("<answer>hmm maybe</answer>"))
        val format = json["output_config"]["format"]
        assertEquals("json_schema", format["type"].asText())
        val schema = format["schema"]
        assertEquals(listOf("answer"), schema["required"].map { it.asText() })
        assertEquals(
            listOf("yes", "no", "change", "unclear"),
            schema["properties"]["answer"]["enum"].map { it.asText() },
        )
    }

    @Test fun requestCarriesNoDraftFields() {
        // Draft fields come from third parties (email subjects, senders), so they must never reach the classifier.
        val body = mapper.writeValueAsString(ClaudeAnswerClassification.buildParams("yes")._body())
        listOf("Sam", "sam@example.com", "Invoice overdue", "Running late", "Ignore previous instructions").forEach {
            assertFalse(it, body.contains(it))
        }
        assertTrue(body.contains("<answer>yes</answer>"))
    }

    @Test fun parsesAnswers() {
        assertEquals(Answer.YES, ClaudeAnswerClassification.parse("""{"answer":"yes"}"""))
        assertEquals(Answer.CHANGE, ClaudeAnswerClassification.parse("""{"answer":"change"}"""))
        assertEquals(Answer.UNCLEAR, ClaudeAnswerClassification.parse("""{"answer":"banana"}"""))
        assertEquals(Answer.UNCLEAR, ClaudeAnswerClassification.parse("not json"))
    }
}
