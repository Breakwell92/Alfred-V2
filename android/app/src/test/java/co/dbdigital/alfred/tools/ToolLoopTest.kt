package co.dbdigital.alfred.tools

import co.dbdigital.alfred.llm.FakeLlmProvider
import co.dbdigital.alfred.llm.LlmReply
import co.dbdigital.alfred.llm.Message
import co.dbdigital.alfred.llm.Part
import co.dbdigital.alfred.llm.Role
import co.dbdigital.alfred.llm.StopReason
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolLoopTest {
    private val user = Message(Role.USER, listOf(Part.Text("hi")))
    private val approve = ConfirmationHandler { _, _ -> true }

    private fun text(t: String) = LlmReply(Message(Role.ASSISTANT, listOf(Part.Text(t))), StopReason.END_TURN)
    private fun calls(vararg c: Part.ToolCall, payload: Any? = null) =
        LlmReply(Message(Role.ASSISTANT, c.toList(), payload), StopReason.TOOL_USE)
    private fun call(id: String, name: String) = Part.ToolCall(id, name, buildJsonObject { })

    @Test
    fun plainAnswerOneRound() = runTest {
        val loop = ToolLoop(FakeLlmProvider(text("Hello Dan.")), registryOf(), approve)
        val out = loop.run(listOf(user), "sys", "dyn")
        assertEquals("Hello Dan.", out.replyText)
        assertEquals(2, out.history.size)
        assertEquals(Role.USER, out.history[0].role)
        assertEquals(Role.ASSISTANT, out.history[1].role)
    }

    @Test
    fun toolRoundThenAnswer() = runTest {
        val provider = FakeLlmProvider(calls(call("c1", "get_current_time")), text("It is noon."))
        val loop = ToolLoop(provider, registryOf(FakeLocalTool("get_current_time")), approve)
        val out = loop.run(listOf(user), "sys", "dyn")
        assertEquals("It is noon.", out.replyText)
        assertEquals(2, provider.received.size)
        assertEquals(listOf("get_current_time"), provider.received[0].tools.map { it.name })
        val last = provider.received[1].messages.last()
        assertEquals(Role.USER, last.role)
        val part = last.parts.single() as Part.ToolResultPart
        assertEquals("c1", part.callId)
        assertEquals("ok:get_current_time", part.content)
    }

    @Test
    fun parallelCallsOneResultMessage() = runTest {
        val provider = FakeLlmProvider(calls(call("a", "t1"), call("b", "t2")), text("done"))
        val loop = ToolLoop(provider, registryOf(FakeLocalTool("t1"), FakeLocalTool("t2")), approve)
        val out = loop.run(listOf(user), "s", "d")
        val results = out.history.filter { it.role == Role.USER && it.parts.any { p -> p is Part.ToolResultPart } }
        assertEquals(1, results.size)
        assertEquals(listOf("a", "b"), results[0].parts.map { (it as Part.ToolResultPart).callId })
    }

    @Test
    fun toolExceptionBecomesErrorResult() = runTest {
        val bad = FakeLocalTool("boom", { throw IllegalArgumentException("bad hour") })
        val provider = FakeLlmProvider(calls(call("x", "boom")), text("ok"))
        val out = ToolLoop(provider, registryOf(bad), approve).run(listOf(user), "s", "d")
        val part = provider.received[1].messages.last().parts.single() as Part.ToolResultPart
        assertTrue(part.isError)
        assertEquals("bad hour", part.content)
        assertEquals("ok", out.replyText)
    }

    @Test
    fun declinedConfirmationIsError() = runTest {
        val tool = FakeLocalTool("danger", requiresConfirmation = true)
        val provider = FakeLlmProvider(calls(call("d", "danger")), text("ok"))
        ToolLoop(provider, registryOf(tool), { _, _ -> false }).run(listOf(user), "s", "d")
        val part = provider.received[1].messages.last().parts.single() as Part.ToolResultPart
        assertTrue(part.isError)
        assertEquals("Dan declined", part.content)
    }

    @Test
    fun stopsAfterMaxRounds() = runTest {
        val provider = FakeLlmProvider(List(10) { calls(call("c$it", "t")) })
        val out = ToolLoop(provider, registryOf(FakeLocalTool("t")), approve).run(listOf(user), "s", "d")
        assertEquals(6, provider.received.size)
        assertEquals("Sorry, I couldn't finish that.", out.replyText)
    }

    @Test
    fun maxTokensDoesNotKeepUnpairedToolUse() = runTest {
        val cut = LlmReply(Message(Role.ASSISTANT, listOf(call("c", "t"))), StopReason.MAX_TOKENS)
        val out = ToolLoop(FakeLlmProvider(cut), registryOf(FakeLocalTool("t")), approve).run(listOf(user), "s", "d")
        assertEquals("Sorry, that answer ran too long. Try asking more simply.", out.replyText)
        assertEquals(listOf(user), out.history)
    }

    @Test
    fun assistantPayloadPreserved() = runTest {
        val provider = FakeLlmProvider(calls(call("c", "t"), payload = "X"), text("fin"))
        val out = ToolLoop(provider, registryOf(FakeLocalTool("t")), approve).run(listOf(user), "s", "d")
        assertEquals("X", provider.received[1].messages[1].providerPayload)
        assertEquals("X", out.history[1].providerPayload)
    }
}
