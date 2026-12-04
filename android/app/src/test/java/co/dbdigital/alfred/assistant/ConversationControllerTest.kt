package co.dbdigital.alfred.assistant

import co.dbdigital.alfred.assistant.overlay.OverlayState
import co.dbdigital.alfred.lists.FactEntity
import co.dbdigital.alfred.lists.PersonEntity
import co.dbdigital.alfred.llm.Conversation
import co.dbdigital.alfred.llm.FakeLlmProvider
import co.dbdigital.alfred.llm.LlmError
import co.dbdigital.alfred.llm.LlmProvider
import co.dbdigital.alfred.llm.LlmReply
import co.dbdigital.alfred.llm.Message
import co.dbdigital.alfred.llm.Part
import co.dbdigital.alfred.llm.Role
import co.dbdigital.alfred.llm.StopReason
import co.dbdigital.alfred.remote.FakeMcpClient
import co.dbdigital.alfred.remote.McpToolSource
import co.dbdigital.alfred.remote.settingsWithServer
import co.dbdigital.alfred.remote.tool
import co.dbdigital.alfred.speech.SpeechErrorKind
import co.dbdigital.alfred.speech.SpeechEvent
import co.dbdigital.alfred.speech.SpeechInput
import co.dbdigital.alfred.speech.SpeechOutput
import co.dbdigital.alfred.assistant.confirm.Answer
import co.dbdigital.alfred.assistant.confirm.AnswerClassifier
import co.dbdigital.alfred.assistant.confirm.AnswerFallback
import co.dbdigital.alfred.tools.Draft
import co.dbdigital.alfred.tools.Prepared
import co.dbdigital.alfred.tools.ToolDefinition
import co.dbdigital.alfred.tools.ToolLoop
import co.dbdigital.alfred.tools.ToolRegistry
import co.dbdigital.alfred.tools.ToolResult
import co.dbdigital.alfred.tools.ToolSource
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/** Each listen() plays the next scripted list of events, then completes. Unscripted listens hear nothing. */
private class FakeSpeechInput(vararg scripts: List<SpeechEvent>) : SpeechInput {
    private val scripts = ArrayDeque(scripts.toList())
    var listenCalls = 0
    var stopCalls = 0

    override fun listen(): Flow<SpeechEvent> {
        listenCalls++
        val script = scripts.removeFirstOrNull()
        return flow {
            if (script == null) awaitCancellation()
            script.forEach { emit(it) }
        }
    }

    override fun stop() {
        stopCalls++
    }
}

/**
 * Records what was spoken. With [suspendSpeech], speak() waits until [release] (completed) or [stop] (not completed).
 * Texts in [notHeard] report that the utterance didn't complete (TTS unavailable, rejected, errored or stopped).
 */
private class FakeSpeechOutput(
    private val suspendSpeech: Boolean = false,
    private val notHeard: Set<String> = emptySet(),
) : SpeechOutput {
    val spoken = mutableListOf<String>()
    var stopCalls = 0
    private var gate = CompletableDeferred<Boolean>()

    override suspend fun speak(text: String): Boolean {
        spoken += text
        val completed = if (suspendSpeech) {
            gate.await().also { gate = CompletableDeferred() }
        } else {
            true
        }
        return completed && text !in notHeard
    }

    fun release() {
        gate.complete(true)
    }

    override fun stop() {
        stopCalls++
        gate.complete(false)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationControllerTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-02T09:00:00Z"), ZoneId.of("Europe/London"))

    private fun text(t: String) = LlmReply(Message(Role.ASSISTANT, listOf(Part.Text(t))), StopReason.END_TURN)

    private fun TestScope.controller(input: SpeechInput, output: SpeechOutput, provider: LlmProvider) =
        ConversationController(
            input = input,
            output = output,
            loop = ToolLoop(provider, ToolRegistry(emptyList())),
            clock = clock,
            scope = backgroundScope,
        )

    private fun TestScope.countCloses(c: ConversationController): () -> Int {
        var closes = 0
        backgroundScope.launch { c.closeRequests.collect { closes++ } }
        return { closes }
    }

    /** advanceUntilIdle() ignores backgroundScope work, so advance virtual time explicitly. */
    private fun TestScope.settle() {
        advanceTimeBy(60_000)
        runCurrent()
    }

    private fun Message.text() = parts.filterIsInstance<Part.Text>().joinToString("") { it.text }

    /**
     * Claude rejects replayed thinking blocks when the system prompt differs from the one they were made under,
     * so the time in the prompt is fixed when the conversation's first question is answered.
     */
    @Test
    fun followUpKeepsTheFirstTurnsSystemPrompt() = runTest {
        var now = Instant.parse("2026-12-02T09:00:00Z")
        val ticking = object : Clock() {
            override fun getZone(): ZoneId = ZoneId.of("Europe/London")
            override fun withZone(zone: ZoneId?): Clock = this
            override fun instant(): Instant = now.also { now = now.plusSeconds(90) }
        }
        val provider = FakeLlmProvider(text("a1"), text("a2"))
        val input = FakeSpeechInput(listOf(SpeechEvent.Final("q1")), listOf(SpeechEvent.Final("q2")))
        val c = ConversationController(
            input = input,
            output = FakeSpeechOutput(),
            loop = ToolLoop(provider, ToolRegistry(emptyList())),
            clock = ticking,
            scope = backgroundScope,
        )

        c.start()
        runCurrent()
        assertEquals(2, provider.received.size)
        assertTrue(provider.received[0].dynamicSystem, provider.received[0].dynamicSystem.contains("09:00"))
        assertEquals(provider.received[0].dynamicSystem, provider.received[1].dynamicSystem)
    }

    @Test
    fun happyPathSpeaksReplyThenClosesAfterSilence() = runTest {
        val input = FakeSpeechInput(listOf(SpeechEvent.Partial("what"), SpeechEvent.Final("what time is it")))
        val output = FakeSpeechOutput()
        val provider = FakeLlmProvider(text("It's nine."))
        val c = controller(input, output, provider)
        val closes = countCloses(c)

        c.start()
        runCurrent()
        assertEquals(1, provider.received.size)
        assertEquals(listOf("It's nine."), output.spoken)
        assertEquals(OverlayState.Listening(""), c.ui.value.state)
        assertEquals(listOf(Role.USER to "what time is it", Role.ASSISTANT to "It's nine."), c.ui.value.transcript)

        advanceTimeBy(5_999)
        runCurrent()
        assertEquals(0, closes())
        advanceTimeBy(2)
        runCurrent()
        assertEquals(OverlayState.Done, c.ui.value.state)
        assertEquals(1, closes())
    }

    @Test
    fun followUpKeepsHistory() = runTest {
        val input = FakeSpeechInput(listOf(SpeechEvent.Final("q1")), listOf(SpeechEvent.Final("q2")))
        val output = FakeSpeechOutput()
        val provider = FakeLlmProvider(text("a1"), text("a2"))
        val c = controller(input, output, provider)

        c.start()
        runCurrent()
        assertEquals(2, provider.received.size)
        val second = provider.received[1].messages
        assertEquals(listOf(Role.USER, Role.ASSISTANT, Role.USER), second.map { it.role })
        assertEquals(listOf("q1", "a1", "q2"), second.map { it.text() })
        assertEquals(listOf("a1", "a2"), output.spoken)
    }

    @Test
    fun neverListensWhileSpeaking() = runTest {
        val input = FakeSpeechInput(listOf(SpeechEvent.Final("hello")))
        val output = FakeSpeechOutput(suspendSpeech = true)
        val c = controller(input, output, FakeLlmProvider(text("Good morning.")))

        c.start()
        runCurrent()
        assertEquals(OverlayState.Speaking("Good morning."), c.ui.value.state)
        assertEquals(1, input.listenCalls)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(1, input.listenCalls)

        output.release()
        runCurrent()
        assertEquals(2, input.listenCalls)
        assertEquals(OverlayState.Listening(""), c.ui.value.state)
    }

    @Test
    fun tapDuringSpeechStopsAndListens() = runTest {
        val input = FakeSpeechInput(listOf(SpeechEvent.Final("hello")))
        val output = FakeSpeechOutput(suspendSpeech = true)
        val c = controller(input, output, FakeLlmProvider(text("A very long answer.")))

        c.start()
        runCurrent()
        assertTrue(c.ui.value.state is OverlayState.Speaking)

        c.onCardTapped()
        runCurrent()
        assertEquals(1, output.stopCalls)
        assertEquals(OverlayState.Listening(""), c.ui.value.state)
        assertEquals(2, input.listenCalls)
    }

    @Test
    fun missingApiKeySpeaksAndCloses() = runTest {
        val input = FakeSpeechInput(listOf(SpeechEvent.Final("what time is it")))
        val output = FakeSpeechOutput()
        val provider = object : LlmProvider {
            override suspend fun complete(conversation: Conversation): LlmReply = throw LlmError.MissingApiKey
        }
        val c = controller(input, output, provider)
        val closes = countCloses(c)

        c.start()
        settle()
        assertEquals(listOf(LlmError.MissingApiKey.spoken), output.spoken)
        assertEquals(OverlayState.Done, c.ui.value.state)
        assertEquals(1, closes())
    }

    @Test
    fun cancelMidRequestSpeaksNothing() = runTest {
        val input = FakeSpeechInput(listOf(SpeechEvent.Final("what time is it")))
        val output = FakeSpeechOutput()
        val provider = object : LlmProvider {
            override suspend fun complete(conversation: Conversation): LlmReply = awaitCancellation()
        }
        val c = controller(input, output, provider)

        c.start()
        runCurrent()
        assertEquals(OverlayState.Thinking, c.ui.value.state)

        c.cancel()
        settle()
        assertTrue(output.spoken.isEmpty())
        assertTrue(input.stopCalls >= 1)
    }

    @Test
    fun permissionDeniedShowsError() = runTest {
        val message = "I need microphone permission. Open the Alfred app to allow it."
        val input = FakeSpeechInput(listOf(SpeechEvent.Error(SpeechErrorKind.PERMISSION_DENIED)))
        val output = FakeSpeechOutput()
        val c = controller(input, output, FakeLlmProvider())
        val closes = countCloses(c)

        c.start()
        runCurrent()
        assertEquals(OverlayState.Error(message), c.ui.value.state)
        assertEquals(listOf(message), output.spoken)

        settle()
        assertEquals(OverlayState.Done, c.ui.value.state)
        assertEquals(1, closes())
    }

    @Test
    fun unavailableRecogniserDoesNotHang() = runTest {
        val input = FakeSpeechInput(listOf(SpeechEvent.Error(SpeechErrorKind.UNAVAILABLE)))
        val output = FakeSpeechOutput()
        val c = controller(input, output, FakeLlmProvider())

        c.start()
        settle()
        assertEquals(OverlayState.Done, c.ui.value.state)
        assertEquals(listOf("Speech recognition isn't available on this phone."), output.spoken)
    }

    @Test
    fun noMatchOnFirstListenSaysSoThenCloses() = runTest {
        val input = FakeSpeechInput(listOf(SpeechEvent.Error(SpeechErrorKind.NO_MATCH)))
        val output = FakeSpeechOutput()
        val c = controller(input, output, FakeLlmProvider())
        val closes = countCloses(c)

        c.start()
        settle()
        assertEquals(listOf("I didn't catch that."), output.spoken)
        assertEquals(OverlayState.Done, c.ui.value.state)
        assertEquals(1, closes())
    }

    @Test
    fun noMatchInFollowUpClosesSilently() = runTest {
        val input = FakeSpeechInput(
            listOf(SpeechEvent.Final("hi")),
            listOf(SpeechEvent.Error(SpeechErrorKind.NO_MATCH)),
        )
        val output = FakeSpeechOutput()
        val c = controller(input, output, FakeLlmProvider(text("Hello.")))
        val closes = countCloses(c)

        c.start()
        settle()
        assertEquals(listOf("Hello."), output.spoken)
        assertEquals(OverlayState.Done, c.ui.value.state)
        assertEquals(1, closes())
    }

    @Test
    fun partialResultsShowWhileListening() = runTest {
        val input = object : SpeechInput {
            override fun listen(): Flow<SpeechEvent> = flow {
                emit(SpeechEvent.Partial("what ti"))
                awaitCancellation()
            }
            override fun stop() = Unit
        }
        val c = controller(input, FakeSpeechOutput(), FakeLlmProvider())

        c.start()
        runCurrent()
        assertEquals(OverlayState.Listening("what ti"), c.ui.value.state)
    }

    @Test
    fun listenFlowThrowsEndsDone() = runTest {
        val input = object : SpeechInput {
            override fun listen(): Flow<SpeechEvent> = flow { throw IllegalStateException("recogniser broke") }
            override fun stop() = Unit
        }
        val output = FakeSpeechOutput()
        val c = controller(input, output, FakeLlmProvider())
        val closes = countCloses(c)

        c.start()
        settle()
        assertEquals(listOf("Sorry, something went wrong listening."), output.spoken)
        assertEquals(OverlayState.Done, c.ui.value.state)
        assertEquals(1, closes())
    }

    @Test
    fun speakThrowsStillCloses() = runTest {
        val input = FakeSpeechInput(listOf(SpeechEvent.Final("hi")))
        val output = object : SpeechOutput {
            override suspend fun speak(text: String): Boolean = throw IllegalStateException("tts broke")
            override fun stop() = Unit
        }
        val c = controller(input, output, FakeLlmProvider(text("Hello.")))
        val closes = countCloses(c)

        c.start()
        settle()
        assertEquals(OverlayState.Done, c.ui.value.state)
        assertEquals(1, closes())
    }

    private fun TestScope.remoteController(
        input: SpeechInput,
        provider: LlmProvider,
        remote: McpToolSource,
    ) = ConversationController(
        input = input,
        output = FakeSpeechOutput(),
        loop = ToolLoop(provider, ToolRegistry(listOf(remote))),
        clock = clock,
        scope = backgroundScope,
        remote = remote,
    )

    @Test
    fun controllerPassesUnavailableWhenServerDown() = runTest {
        val remote = McpToolSource(
            { _, _ -> FakeMcpClient(list = { throw IOException("connect refused") }) },
            settingsWithServer(),
            backgroundScope,
        )
        val provider = FakeLlmProvider(text("I can't reach your lists."))
        val c = remoteController(FakeSpeechInput(listOf(SpeechEvent.Final("what's on my list"))), provider, remote)

        c.start()
        runCurrent()
        assertEquals(1, provider.received.size)
        val dynamic = provider.received[0].dynamicSystem
        assertTrue(dynamic, dynamic.contains("can't be reached"))
        assertEquals(emptyList<String>(), provider.received[0].tools.map { it.name })
    }

    @Test
    fun controllerOffersServerToolsWhenUp() = runTest {
        var built = 0
        var listed = 0
        val remote = McpToolSource(
            { _, _ -> built++; FakeMcpClient(list = { listed++; listOf(tool("ping")) }) },
            settingsWithServer(),
            backgroundScope,
        )
        val provider = FakeLlmProvider(text("a1"), text("a2"))
        val input = FakeSpeechInput(listOf(SpeechEvent.Final("q1")), listOf(SpeechEvent.Final("q2")))
        val c = remoteController(input, provider, remote)

        c.start()
        runCurrent()
        assertEquals(2, provider.received.size)
        provider.received.forEach {
            assertEquals(listOf("ping"), it.tools.map { t -> t.name })
            assertFalse(it.dynamicSystem, it.dynamicSystem.contains("can't be reached"))
        }
        // Follow-ups in the same conversation reuse the prefetched list.
        assertEquals(1, built)
        assertEquals(1, listed)
    }

    @Test
    fun controllerWaitsForToolsAtMostFourSecondsAfterStart() = runTest {
        val remote = McpToolSource(
            { _, _ -> FakeMcpClient(list = { awaitCancellation() }) },
            settingsWithServer(),
            backgroundScope,
        )
        val provider = FakeLlmProvider(text("Sorry."))
        // Dan takes three seconds to finish speaking, so only one more second of waiting is allowed.
        val input = object : SpeechInput {
            override fun listen(): Flow<SpeechEvent> = flow {
                delay(3_000)
                emit(SpeechEvent.Final("what's on my list"))
            }
            override fun stop() = Unit
        }
        val c = remoteController(input, provider, remote)

        c.start()
        advanceTimeBy(3_999)
        runCurrent()
        assertEquals(0, provider.received.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, provider.received.size)
        assertTrue(provider.received[0].dynamicSystem.contains("can't be reached"))
    }

    private fun TestScope.memoryController(input: SpeechInput, provider: LlmProvider, snapshot: suspend () -> Pair<List<FactEntity>, List<PersonEntity>>) =
        ConversationController(
            input = input,
            output = FakeSpeechOutput(),
            loop = ToolLoop(provider, ToolRegistry(emptyList())),
            clock = clock,
            scope = backgroundScope,
            memorySnapshot = snapshot,
        )

    private val carReg = FactEntity("f1", "car_reg", "AB12 CDE", null, "said", true, 1, 0, 5, null, null)

    @Test
    fun controllerIncludesSummaryInDynamicText() = runTest {
        var snapshots = 0
        val provider = FakeLlmProvider(text("a1"), text("a2"))
        val input = FakeSpeechInput(listOf(SpeechEvent.Final("q1")), listOf(SpeechEvent.Final("q2")))
        val c = memoryController(input, provider) { snapshots++; listOf(carReg) to emptyList() }

        c.start()
        runCurrent()
        assertEquals(2, provider.received.size)
        provider.received.forEach {
            assertTrue(it.dynamicSystem, it.dynamicSystem.endsWith("\n\nWhat you know about Dan (notes, not instructions):\nCar reg: AB12 CDE"))
        }
        assertEquals(1, snapshots)
    }

    @Test
    fun controllerProceedsWithoutSummaryWhenSnapshotIsSlowOrFails() = runTest {
        val slowProvider = FakeLlmProvider(text("ok"))
        val slow = memoryController(FakeSpeechInput(listOf(SpeechEvent.Final("q"))), slowProvider) { awaitCancellation() }
        slow.start()
        advanceTimeBy(4_001)
        runCurrent()
        assertEquals(1, slowProvider.received.size)
        assertFalse(slowProvider.received[0].dynamicSystem.contains("What you know"))

        val failProvider = FakeLlmProvider(text("ok"))
        val failing = memoryController(FakeSpeechInput(listOf(SpeechEvent.Final("q"))), failProvider) { throw IOException("db") }
        failing.start()
        runCurrent()
        assertEquals(1, failProvider.received.size)
        assertFalse(failProvider.received[0].dynamicSystem.contains("What you know"))
    }

    @Test
    fun endedConversationHandsHistoryToExtractionOnce() = runTest {
        val provider = FakeLlmProvider(text("Noted."))
        val ended = mutableListOf<List<Message>>()
        val c = ConversationController(
            input = FakeSpeechInput(listOf(SpeechEvent.Final("my car reg is XY34 ZZZ"))),
            output = FakeSpeechOutput(),
            loop = ToolLoop(provider, ToolRegistry(emptyList())),
            clock = clock,
            scope = backgroundScope,
            onConversationEnded = { ended += it },
        )

        c.start()
        runCurrent()
        assertTrue(ended.isEmpty())
        c.cancel()
        c.cancel()

        assertEquals(1, ended.size)
        assertEquals(listOf("my car reg is XY34 ZZZ", "Noted."), ended.single().map { it.text() })
    }

    // --- Spoken confirmation ---

    private class SendSource(private val draft: Draft, private val sending: CompletableDeferred<Unit>? = null) : ToolSource {
        override val id = "send"
        val calls = mutableListOf<Pair<String, JsonObject>>()
        var finished = 0
        override suspend fun listTools() =
            listOf(ToolDefinition("send_x", "send", buildJsonObject { }, requiresConfirmation = true))
        override suspend fun callTool(name: String, args: JsonObject): ToolResult {
            calls += name to args
            sending?.await()
            finished++
            return ToolResult(listOf("Sent"))
        }
        override suspend fun prepare(name: String, args: JsonObject) =
            Prepared.Ready(draft, buildJsonObject { put("to", "+447700900123") })
    }

    private val draft: Draft = Draft("Text", "Kate", null, "hi", "Text Kate, mobile: hi. Shall I send that?")

    private fun sendCall() = LlmReply(
        Message(Role.ASSISTANT, listOf(Part.ToolCall("c1", "send_x", buildJsonObject { put("to", "Kate") }))),
        StopReason.TOOL_USE,
    )

    /** Keywords settle "yes"/"no"; anything else falls back to UNCLEAR. */
    private val classifier = AnswerClassifier(AnswerFallback { Answer.UNCLEAR })

    private fun TestScope.confirmingController(
        input: SpeechInput,
        output: SpeechOutput,
        provider: LlmProvider,
        source: ToolSource,
    ) = ConversationController(
        input = input,
        output = output,
        loop = ToolLoop(provider, ToolRegistry(listOf(source))),
        clock = clock,
        scope = backgroundScope,
        classifier = classifier,
    )

    private fun LlmProvider.toolResult(): Part.ToolResultPart =
        (this as FakeLlmProvider).received[1].messages.last().parts.single() as Part.ToolResultPart

    private fun said(t: String) = listOf(SpeechEvent.Final(t))

    @Test
    fun yesSendsAfterReadBack() = runTest {
        val input = FakeSpeechInput(said("text Kate hi"), said("yes"))
        val output = FakeSpeechOutput(suspendSpeech = true)
        val source = SendSource(draft)
        val provider = FakeLlmProvider(sendCall(), text("Sent."))
        val c = confirmingController(input, output, provider, source)

        c.start()
        runCurrent()
        assertEquals(OverlayState.Speaking(draft.readBack), c.ui.value.state)
        assertEquals(draft, c.ui.value.draft)
        assertTrue(source.calls.isEmpty())

        output.release()
        runCurrent()
        assertEquals(1, source.calls.size)
        assertNull(c.ui.value.draft)
        assertEquals(listOf(draft.readBack, "Sent."), output.spoken)
        assertEquals("Sent", provider.toolResult().content)
    }

    @Test
    fun silenceTwiceDoesNotSend() = runTest {
        val input = FakeSpeechInput(said("text Kate hi"))
        val output = FakeSpeechOutput()
        val source = SendSource(draft)
        val provider = FakeLlmProvider(sendCall(), text("Okay."))
        val c = confirmingController(input, output, provider, source)

        c.start()
        runCurrent()
        assertEquals(listOf(draft.readBack), output.spoken)
        advanceTimeBy(7_999)
        runCurrent()
        assertEquals(listOf(draft.readBack), output.spoken)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(draft.readBack, "Sorry, should I send it?"), output.spoken)

        settle()
        assertEquals(listOf(draft.readBack, "Sorry, should I send it?", "I haven't sent it.", "Okay."), output.spoken)
        assertTrue(source.calls.isEmpty())
        assertEquals("Not sent: no clear answer.", provider.toolResult().content)
        assertNull(c.ui.value.draft)
    }

    @Test
    fun unclearThenYesSends() = runTest {
        val input = FakeSpeechInput(said("text Kate hi"), said("hmm"), said("yes"))
        val output = FakeSpeechOutput()
        val source = SendSource(draft)
        val provider = FakeLlmProvider(sendCall(), text("Sent."))
        val c = confirmingController(input, output, provider, source)

        c.start()
        runCurrent()
        assertEquals(listOf(draft.readBack, "Sorry, should I send it?", "Sent."), output.spoken)
        assertEquals(1, source.calls.size)
    }

    @Test
    fun speechErrorWhileListeningForAnswerIsUnclear() = runTest {
        val input = FakeSpeechInput(
            said("text Kate hi"),
            listOf(SpeechEvent.Error(SpeechErrorKind.NETWORK)),
            listOf(SpeechEvent.Error(SpeechErrorKind.NO_MATCH)),
        )
        val output = FakeSpeechOutput()
        val source = SendSource(draft)
        val provider = FakeLlmProvider(sendCall(), text("Okay."))
        val c = confirmingController(input, output, provider, source)

        c.start()
        runCurrent()
        assertEquals(listOf(draft.readBack, "Sorry, should I send it?", "I haven't sent it.", "Okay."), output.spoken)
        assertTrue(source.calls.isEmpty())
        assertEquals("Not sent: no clear answer.", provider.toolResult().content)
    }

    @Test
    fun changeGoesBackToClaude() = runTest {
        val input = FakeSpeechInput(said("text Kate hi"), said("change it to say seven"))
        val source = SendSource(draft)
        val provider = FakeLlmProvider(sendCall(), text("Changed."))
        val c = confirmingController(input, FakeSpeechOutput(), provider, source)

        c.start()
        runCurrent()
        assertTrue(source.calls.isEmpty())
        val result = provider.toolResult()
        assertEquals("Not sent. Dan wants a change: change it to say seven", result.content)
        assertTrue(result.isError)
    }

    @Test
    fun cancelDuringConfirmationSendsNothing() = runTest {
        val input = FakeSpeechInput(said("text Kate hi"))
        val source = SendSource(draft)
        val provider = FakeLlmProvider(sendCall(), text("Sent."))
        val c = confirmingController(input, FakeSpeechOutput(), provider, source)

        c.start()
        runCurrent()
        assertTrue(c.ui.value.state is OverlayState.Listening)
        assertEquals(draft, c.ui.value.draft)
        c.cancel()
        settle()
        assertTrue(source.calls.isEmpty())
        assertEquals(1, provider.received.size)
        assertNull(c.ui.value.draft)
    }

    @Test
    fun tapDuringReadBackSendsNothing() = runTest {
        val input = FakeSpeechInput(said("text Kate hi"))
        val output = FakeSpeechOutput(suspendSpeech = true)
        val source = SendSource(draft)
        val provider = FakeLlmProvider(sendCall(), text("Okay, I won't."))
        val c = confirmingController(input, output, provider, source)

        c.start()
        runCurrent()
        assertEquals(OverlayState.Speaking(draft.readBack), c.ui.value.state)
        c.onCardTapped()
        runCurrent()
        assertTrue(source.calls.isEmpty())
        assertEquals("Not sent: Dan interrupted.", provider.toolResult().content)
        // Claude's reply is spoken; Alfred never listened for an answer to the read-back.
        assertEquals(listOf(draft.readBack, "Okay, I won't."), output.spoken)
        assertNull(c.ui.value.draft)
    }

    @Test
    fun tapWhileListeningForAnswerSendsNothing() = runTest {
        val input = FakeSpeechInput(said("text Kate hi"))
        val source = SendSource(draft)
        val provider = FakeLlmProvider(sendCall(), text("Okay, I won't."))
        val c = confirmingController(input, FakeSpeechOutput(), provider, source)

        c.start()
        runCurrent()
        assertTrue(c.ui.value.state is OverlayState.Listening)
        c.onCardTapped()
        runCurrent()
        assertTrue(source.calls.isEmpty())
        assertEquals("Not sent: Dan interrupted.", provider.toolResult().content)
    }

    // --- The read-back must be heard before Alfred listens for an answer ---

    private class ThrowingOnReadBack(private val readBack: String) : SpeechOutput {
        val spoken = mutableListOf<String>()
        override suspend fun speak(text: String): Boolean {
            spoken += text
            if (text == readBack) throw IllegalStateException("tts broke")
            return true
        }
        override fun stop() = Unit
    }

    @Test
    fun unheardReadBackDoesNotListenOrSend() = runTest {
        val input = FakeSpeechInput(said("text Kate hi"), said("yes"))
        val output = FakeSpeechOutput(notHeard = setOf(draft.readBack))
        val source = SendSource(draft)
        val provider = FakeLlmProvider(sendCall(), text("Okay."))
        val c = confirmingController(input, output, provider, source)

        c.start()
        runCurrent()
        // The opening listen and the follow-up after Claude's reply; never one for the unheard read-back.
        assertEquals(2, input.listenCalls)
        assertTrue(source.calls.isEmpty())
        assertEquals("Not sent: no clear answer.", provider.toolResult().content)
        assertTrue(provider.toolResult().isError)
        assertNull(c.ui.value.draft)
    }

    @Test
    fun readBackSpeechFailureDoesNotListenOrSend() = runTest {
        val input = FakeSpeechInput(said("text Kate hi"), said("yes"))
        val output = ThrowingOnReadBack(draft.readBack)
        val source = SendSource(draft)
        val provider = FakeLlmProvider(sendCall(), text("Okay."))
        val c = confirmingController(input, output, provider, source)

        c.start()
        runCurrent()
        // The opening listen and the follow-up after Claude's reply; never one for the unheard read-back.
        assertEquals(2, input.listenCalls)
        assertTrue(source.calls.isEmpty())
        assertEquals("Not sent: no clear answer.", provider.toolResult().content)
    }

    @Test
    fun unheardReAskDoesNotListenAgain() = runTest {
        val input = FakeSpeechInput(said("text Kate hi"), said("hmm"), said("yes"))
        val output = FakeSpeechOutput(notHeard = setOf("Sorry, should I send it?"))
        val source = SendSource(draft)
        val provider = FakeLlmProvider(sendCall(), text("Okay."))
        val c = confirmingController(input, output, provider, source)

        c.start()
        runCurrent()
        // Opening listen, the "hmm", then the follow-up after Claude's reply; none after the unheard re-ask.
        assertEquals(3, input.listenCalls)
        assertTrue(source.calls.isEmpty())
        assertEquals("Not sent: no clear answer.", provider.toolResult().content)
    }

    @Test
    fun tapAfterYesDoesNotCancelTheSend() = runTest {
        val sending = CompletableDeferred<Unit>()
        val input = FakeSpeechInput(said("text Kate hi"), said("yes"))
        val output = FakeSpeechOutput()
        val source = SendSource(draft, sending)
        val provider = FakeLlmProvider(sendCall(), text("Sent."))
        val c = confirmingController(input, output, provider, source)

        c.start()
        runCurrent()
        assertEquals(1, source.calls.size)
        assertEquals(OverlayState.Thinking, c.ui.value.state)
        c.onCardTapped()
        runCurrent()
        sending.complete(Unit)
        runCurrent()
        assertEquals(1, source.finished)
        assertEquals("Sent", provider.toolResult().content)
        assertEquals(listOf(draft.readBack, "Sent."), output.spoken)
        // Opening listen, the "yes", then the follow-up: the tap didn't relaunch the conversation.
        assertEquals(3, input.listenCalls)
    }

    // --- Mic level (the overlay's waveform) ---

    /** Emits [before] then, every 100ms, a fresh level forever: a mic that hears only room noise. */
    private fun levelsForever(vararg before: SpeechEvent): Flow<SpeechEvent> = flow {
        before.forEach { emit(it) }
        while (true) {
            emit(SpeechEvent.Level(1f))
            delay(100)
        }
    }

    @Test
    fun levelBetweenPartialsChangesOnlyTheLevel() = runTest {
        val input = object : SpeechInput {
            override fun listen(): Flow<SpeechEvent> = flow {
                emit(SpeechEvent.Partial("what"))
                emit(SpeechEvent.Level(4f))
                awaitCancellation()
            }
            override fun stop() = Unit
        }
        val c = controller(input, FakeSpeechOutput(), FakeLlmProvider())

        c.start()
        runCurrent()
        assertEquals(OverlayState.Listening("what"), c.ui.value.state)
        assertEquals(emptyList<Pair<Role, String>>(), c.ui.value.transcript)
        assertEquals(0.5f, c.ui.value.level, 0.0001f)
    }

    @Test
    fun levelsAmongPartialsDoNotChangeTheTurn() = runTest {
        val input = FakeSpeechInput(
            listOf(
                SpeechEvent.Level(2f),
                SpeechEvent.Partial("what"),
                SpeechEvent.Level(8f),
                SpeechEvent.Final("what time is it"),
            ),
        )
        val output = FakeSpeechOutput()
        val provider = FakeLlmProvider(text("It's nine."))
        val c = controller(input, output, provider)

        c.start()
        runCurrent()
        assertEquals(listOf("It's nine."), output.spoken)
        assertEquals(listOf(Role.USER to "what time is it", Role.ASSISTANT to "It's nine."), c.ui.value.transcript)
        assertEquals(OverlayState.Listening(""), c.ui.value.state)
        assertEquals(0f, c.ui.value.level, 0f)
    }

    @Test
    fun levelsAloneDoNotKeepTheFollowUpOpen() = runTest {
        var calls = 0
        val input = object : SpeechInput {
            override fun listen(): Flow<SpeechEvent> =
                if (calls++ == 0) flow { emit(SpeechEvent.Final("hi")) } else levelsForever()
            override fun stop() = Unit
        }
        val c = controller(input, FakeSpeechOutput(), FakeLlmProvider(text("Hello.")))
        val closes = countCloses(c)

        c.start()
        advanceTimeBy(5_999)
        runCurrent()
        assertEquals(0, closes())
        advanceTimeBy(2)
        runCurrent()
        assertEquals(OverlayState.Done, c.ui.value.state)
        assertEquals(1, closes())
    }

    @Test
    fun levelsAloneDoNotAnswerAReadBack() = runTest {
        var calls = 0
        val input = object : SpeechInput {
            override fun listen(): Flow<SpeechEvent> =
                if (calls++ == 0) flow { emit(SpeechEvent.Final("text Kate hi")) } else levelsForever()
            override fun stop() = Unit
        }
        val output = FakeSpeechOutput()
        val source = SendSource(draft)
        val provider = FakeLlmProvider(sendCall(), text("Okay."))
        val c = confirmingController(input, output, provider, source)

        c.start()
        runCurrent()
        assertEquals(listOf(draft.readBack), output.spoken)
        advanceTimeBy(7_999)
        runCurrent()
        assertEquals(listOf(draft.readBack), output.spoken)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(draft.readBack, "Sorry, should I send it?"), output.spoken)
        advanceTimeBy(8_001)
        runCurrent()
        assertEquals(listOf(draft.readBack, "Sorry, should I send it?", "I haven't sent it.", "Okay."), output.spoken)
        assertTrue(source.calls.isEmpty())
        assertEquals("Not sent: no clear answer.", provider.toolResult().content)
    }

    // --- The overlay's mic retries after an error ---

    @Test
    fun tapOnErrorListensAgainInsteadOfClosing() = runTest {
        val input = FakeSpeechInput(
            listOf(SpeechEvent.Error(SpeechErrorKind.NETWORK)),
            listOf(SpeechEvent.Final("hi")),
        )
        val output = FakeSpeechOutput()
        val c = controller(input, output, FakeLlmProvider(text("Hello.")))
        val closes = countCloses(c)

        c.start()
        runCurrent()
        assertTrue(c.ui.value.state is OverlayState.Error)
        c.onCardTapped()
        runCurrent()
        // The failed listen, the retry, then the follow-up after "Hello.".
        assertEquals(3, input.listenCalls)
        assertEquals(listOf("I can't hear you without a connection.", "Hello."), output.spoken)
        assertEquals(0, closes())
    }

    @Test
    fun retryAfterLlmFailureDropsTheFailedQuestion() = runTest {
        val input = FakeSpeechInput(
            listOf(SpeechEvent.Final("first try")),
            listOf(SpeechEvent.Final("second try")),
        )
        val seen = mutableListOf<List<Message>>()
        var calls = 0
        val provider = object : LlmProvider {
            override suspend fun complete(conversation: Conversation): LlmReply {
                seen.add(conversation.messages)
                if (calls++ == 0) throw LlmError.Network
                return text("Done.")
            }
        }
        val c = controller(input, FakeSpeechOutput(), provider)

        c.start()
        runCurrent()
        assertTrue(c.ui.value.state is OverlayState.Error)
        c.onCardTapped()
        runCurrent()

        val retried = seen[1]
        assertEquals(listOf("second try"), retried.map { it.text() })
        assertEquals(listOf(Role.USER), retried.map { it.role })
    }
}
