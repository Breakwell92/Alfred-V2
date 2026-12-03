package co.dbdigital.alfred.tools

import co.dbdigital.alfred.llm.FakeLlmProvider
import co.dbdigital.alfred.llm.LlmReply
import co.dbdigital.alfred.llm.Message
import co.dbdigital.alfred.llm.Part
import co.dbdigital.alfred.llm.Role
import co.dbdigital.alfred.llm.StopReason
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolLoopConfirmationTest {
    private val user = Message(Role.USER, listOf(Part.Text("hi")))
    private val prepared = buildJsonObject { put("to", "+447700900123") }

    private class FakeSource(var prepare: (JsonObject) -> Prepared) : ToolSource {
        override val id = "fake"
        val calls = mutableListOf<Pair<String, JsonObject>>()
        override suspend fun listTools() = listOf(
            ToolDefinition("send_x", "send", buildJsonObject { }, requiresConfirmation = true),
            ToolDefinition("plain", "plain", buildJsonObject { }),
            ToolDefinition("secret", "hidden helper", buildJsonObject { }, hidden = true),
        )
        override suspend fun callTool(name: String, args: JsonObject): ToolResult {
            calls += name to args
            return ToolResult(listOf("done:$name"))
        }
        override suspend fun prepare(name: String, args: JsonObject) = prepare(args)
    }

    private fun draft(body: String = "hello") = Draft("Text", "Kat", null, body, "Text to Kat: $body")
    private fun ready(body: String = "hello") = Prepared.Ready(draft(body), prepared)
    private fun call(id: String, name: String) = Part.ToolCall(id, name, buildJsonObject { put("to", "Kat") })
    private fun calls(vararg c: Part.ToolCall) =
        LlmReply(Message(Role.ASSISTANT, c.toList()), StopReason.TOOL_USE)
    private fun text(t: String) = LlmReply(Message(Role.ASSISTANT, listOf(Part.Text(t))), StopReason.END_TURN)

    private class Run(val source: FakeSource, val results: List<Part.ToolResultPart>, val handlerCalls: Int)

    private suspend fun run(
        source: FakeSource,
        reply: LlmReply,
        handler: suspend (Draft) -> ConfirmOutcome,
    ): Run {
        val provider = FakeLlmProvider(reply, text("ok"))
        var n = 0
        val loop = ToolLoop(provider, ToolRegistry(listOf(source)))
        loop.run(listOf(user), "s", "d") { d -> n++; handler(d) }
        val results = provider.received[1].messages.last().parts.map { it as Part.ToolResultPart }
        return Run(source, results, n)
    }

    private fun assertDeclined(r: Run, content: String) {
        assertTrue(r.source.calls.isEmpty())
        assertEquals(content, r.results.single().content)
        assertTrue(r.results.single().isError)
    }

    @Test
    fun yesRunsToolWithPreparedArgs() = runTest {
        val r = run(FakeSource { ready() }, calls(call("1", "send_x"))) { ConfirmOutcome.Yes }
        assertEquals(listOf("send_x" to prepared), r.source.calls)
        assertEquals("done:send_x", r.results.single().content)
    }

    @Test
    fun noDoesNotRun() = runTest {
        assertDeclined(run(FakeSource { ready() }, calls(call("1", "send_x"))) { ConfirmOutcome.No }, "Not sent: Dan said no.")
    }

    @Test
    fun changeReturnsWords() = runTest {
        val r = run(FakeSource { ready() }, calls(call("1", "send_x"))) { ConfirmOutcome.Change("make it seven") }
        assertDeclined(r, "Not sent. Dan wants a change: make it seven")
    }

    @Test
    fun unclearDoesNotRun() = runTest {
        assertDeclined(run(FakeSource { ready() }, calls(call("1", "send_x"))) { ConfirmOutcome.Unclear }, "Not sent: no clear answer.")
    }

    @Test
    fun interruptedDoesNotRun() = runTest {
        assertDeclined(run(FakeSource { ready() }, calls(call("1", "send_x"))) { ConfirmOutcome.Interrupted }, "Not sent: Dan interrupted.")
    }

    @Test
    fun refusedPrepareIsError() = runTest {
        val r = run(FakeSource { Prepared.Refused("I don't know anyone called Kat") }, calls(call("1", "send_x"))) { ConfirmOutcome.Yes }
        assertDeclined(r, "I don't know anyone called Kat")
        assertEquals(0, r.handlerCalls)
    }

    @Test
    fun tooLongIsRefusedBeforeReadBack() = runTest {
        val long = run(FakeSource { ready("x".repeat(601)) }, calls(call("1", "send_x"))) { ConfirmOutcome.Yes }
        assertDeclined(long, "That's too long to read back. Make it shorter.")
        assertEquals(0, long.handlerCalls)
        val ok = run(FakeSource { ready("x".repeat(600)) }, calls(call("1", "send_x"))) { ConfirmOutcome.Yes }
        assertEquals(1, ok.handlerCalls)
        assertEquals(1, ok.source.calls.size)
    }

    @Test
    fun handlerExceptionDoesNotSend() = runTest {
        val r = run(FakeSource { ready() }, calls(call("1", "send_x"))) { throw IllegalStateException("boom") }
        assertTrue(r.source.calls.isEmpty())
        assertTrue(r.results.single().isError)
    }

    @Test
    fun twoSendsConfirmedInOrder() = runTest {
        val events = mutableListOf<String>()
        val r = run(FakeSource { ready() }, calls(call("a", "send_x"), call("b", "plain"), call("c", "send_x"))) { d ->
            events += "start"
            delay(100)
            events += "end"
            ConfirmOutcome.Yes
        }
        assertEquals(listOf("start", "end", "start", "end"), events)
        assertEquals(listOf("a", "b", "c"), r.results.map { it.callId })
        assertEquals(2, r.handlerCalls)
    }

    @Test
    fun toolNotOfferedIsRefusedWithoutRunning() = runTest {
        val r = run(FakeSource { ready() }, calls(call("1", "secret"), call("2", "made_up"))) { ConfirmOutcome.Yes }
        assertTrue(r.source.calls.isEmpty())
        assertEquals(0, r.handlerCalls)
        assertEquals(listOf("That tool isn't available.", "That tool isn't available."), r.results.map { it.content })
        assertTrue(r.results.all { it.isError })
    }

    @Test
    fun unmarkedToolRunsWithoutPrompt() = runTest {
        val r = run(FakeSource { ready() }, calls(call("1", "plain"))) { ConfirmOutcome.Yes }
        assertEquals(0, r.handlerCalls)
        assertEquals("done:plain", r.results.single().content)
    }
}
