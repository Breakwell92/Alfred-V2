package co.dbdigital.alfred.llm.claude

import co.dbdigital.alfred.assistant.confirm.Answer
import co.dbdigital.alfred.tools.Draft
import com.anthropic.core.jsonMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeAnswerClassifierTest {
    private val mapper = jsonMapper()
    private val draft = Draft("Email", "Sam", "Hi", "Running late", "Email to Sam: Running late")

    @Test fun paramsUseHaikuWithAnswerSchema() {
        val json = mapper.valueToTree<com.fasterxml.jackson.databind.JsonNode>(
            ClaudeAnswerClassification.buildParams("hmm maybe", draft)._body(),
        )
        assertEquals("claude-haiku-5-5", json["model"].asText())
        assertFalse(json.has("temperature"))
        val user = json["messages"][0]["content"].asText()
        assertTrue(user.contains("Email to Sam: Running late"))
        assertTrue(user.contains("hmm maybe"))
        val format = json["output_config"]["format"]
        assertEquals("json_schema", format["type"].asText())
        val schema = format["schema"]
        assertEquals(listOf("answer"), schema["required"].map { it.asText() })
        assertEquals(
            listOf("yes", "no", "change", "unclear"),
            schema["properties"]["answer"]["enum"].map { it.asText() },
        )
    }

    @Test fun parsesAnswers() {
        assertEquals(Answer.YES, ClaudeAnswerClassification.parse("""{"answer":"yes"}"""))
        assertEquals(Answer.CHANGE, ClaudeAnswerClassification.parse("""{"answer":"change"}"""))
        assertEquals(Answer.UNCLEAR, ClaudeAnswerClassification.parse("""{"answer":"banana"}"""))
        assertEquals(Answer.UNCLEAR, ClaudeAnswerClassification.parse("not json"))
    }
}
