package co.dbdigital.alfred.llm

import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class LlmReplyTest {
    @Test
    fun emptyEndTurnSaysDone() {
        val reply = LlmReply(Message(Role.ASSISTANT, emptyList()), StopReason.END_TURN)
        assertEquals("Done.", reply.text)
    }

    @Test
    fun toolCallsExtracted() {
        val reply = LlmReply(
            Message(
                Role.ASSISTANT,
                listOf(
                    Part.Text("Right away."),
                    Part.ToolCall("1", "set_alarm", JsonObject(emptyMap())),
                    Part.ToolCall("2", "set_timer", JsonObject(emptyMap())),
                ),
            ),
            StopReason.TOOL_USE,
        )
        assertEquals(2, reply.toolCalls.size)
        assertEquals("Right away.", reply.text)
    }
}
