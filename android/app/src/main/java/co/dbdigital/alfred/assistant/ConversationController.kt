package co.dbdigital.alfred.assistant

import android.util.Log
import co.dbdigital.alfred.assistant.overlay.OverlayState
import co.dbdigital.alfred.assistant.overlay.OverlayUi
import co.dbdigital.alfred.di.ApplicationScope
import co.dbdigital.alfred.lists.FactEntity
import co.dbdigital.alfred.lists.PersonEntity
import co.dbdigital.alfred.llm.LlmError
import co.dbdigital.alfred.llm.Message
import co.dbdigital.alfred.llm.Part
import co.dbdigital.alfred.llm.Role
import co.dbdigital.alfred.llm.SystemPrompt
import co.dbdigital.alfred.memory.ExtractionQueue
import co.dbdigital.alfred.memory.MemoryRepository
import co.dbdigital.alfred.memory.MemorySummary
import co.dbdigital.alfred.remote.McpToolSource
import co.dbdigital.alfred.remote.RemoteStatus
import co.dbdigital.alfred.speech.SpeechErrorKind
import co.dbdigital.alfred.speech.SpeechEvent
import co.dbdigital.alfred.speech.SpeechInput
import co.dbdigital.alfred.speech.SpeechOutput
import co.dbdigital.alfred.tools.ConfirmOutcome
import co.dbdigital.alfred.tools.ConfirmationHandler
import co.dbdigital.alfred.tools.ToolLoop
import java.time.Clock
import java.time.ZonedDateTime
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One spoken conversation: listen → think (tool loop) → speak → listen for a follow-up, until
 * silence or an error ends it. Everything runs sequentially in a single job, so Alfred never
 * listens while it is speaking. History lives only as long as this controller.
 */
class ConversationController(
    private val input: SpeechInput,
    private val output: SpeechOutput,
    private val loop: ToolLoop,
    private val clock: Clock,
    private val scope: CoroutineScope,
    private val followUpWindowMs: Long = 6000,
    /** The Alfred server's tools; null leaves them out (tests that don't need them). */
    private val remote: McpToolSource? = null,
    /** Reads the facts and people for the memory summary; null leaves the summary out. */
    private val memorySnapshot: (suspend () -> Pair<List<FactEntity>, List<PersonEntity>>)? = null,
    /** Receives the history once, when the conversation is cancelled (fact extraction). */
    private val onConversationEnded: ((List<Message>) -> Unit)? = null,
) {
    private val _ui = MutableStateFlow(OverlayUi(OverlayState.Idle, emptyList()))
    val ui: StateFlow<OverlayUi> = _ui.asStateFlow()

    private val closes = Channel<Unit>(Channel.CONFLATED)
    val closeRequests: Flow<Unit> = closes.receiveAsFlow()

    private var history: List<Message> = emptyList()

    /** The time, server status and memory part of the system prompt, fixed at the conversation's first answer. */
    private var dynamicSystem: String? = null
    private var job: Job? = null
    private var followUp = false
    private var ended = false

    /** Completes once the server's tools have arrived, or [REMOTE_TOOLS_DEADLINE_MS] after [start]. */
    private var remoteTools: Deferred<Unit>? = null

    /** The memory summary, built once at [start] (null when empty, failed, or not ready within [REMOTE_TOOLS_DEADLINE_MS]). */
    private var memory: Deferred<String?>? = null

    fun start() {
        memorySnapshot?.let { snapshot ->
            memory = scope.async {
                try {
                    withTimeoutOrNull(REMOTE_TOOLS_DEADLINE_MS) {
                        val (facts, people) = snapshot()
                        MemorySummary.build(facts, people)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Memory summary failed", e)
                    null
                }
            }
        }
        remote?.let { r ->
            r.prefetch()
            remoteTools = scope.async { r.awaitTools(REMOTE_TOOLS_DEADLINE_MS) }
        }
        launchConversation(followUp = false)
    }

    fun onCardTapped() {
        when (_ui.value.state) {
            is OverlayState.Speaking -> {
                // Cancel first so the interrupted job can't carry on once speak() returns.
                job?.cancel()
                output.stop()
                launchConversation(followUp = true)
            }
            is OverlayState.Listening -> launchConversation(followUp)
            else -> Unit
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        if (!ended) {
            ended = true
            onConversationEnded?.invoke(history)
        }
        remoteTools?.cancel()
        memory?.cancel()
        input.stop()
        output.stop()
    }

    /** Cancels any running conversation job and starts a new one once it has finished. */
    private fun launchConversation(followUp: Boolean) {
        val previous = job
        previous?.cancel()
        job = scope.launch {
            previous?.join()
            converse(followUp)
        }
    }

    private suspend fun converse(startInFollowUp: Boolean) {
        followUp = startInFollowUp
        while (true) {
            when (val heard = listen(followUp)) {
                is Heard.Text -> {
                    if (!answer(heard.text)) return
                    followUp = true
                }
                Heard.Silence -> return finish()
                is Heard.Failed -> return when {
                    heard.kind == SpeechErrorKind.NO_MATCH && followUp -> finish()
                    heard.kind == SpeechErrorKind.NO_MATCH -> {
                        say(DIDNT_CATCH_THAT)
                        finish()
                    }
                    else -> fail(spokenFor(heard.kind))
                }
            }
        }
    }

    private sealed interface Heard {
        data class Text(val text: String) : Heard
        data object Silence : Heard
        data class Failed(val kind: SpeechErrorKind) : Heard
    }

    /** A recogniser that throws (rather than emitting an error) is treated as a listening failure. */
    private suspend fun listen(followUp: Boolean): Heard = try {
        listenOnce(followUp)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Speech input failed", e)
        Heard.Failed(SpeechErrorKind.OTHER)
    }

    /** In follow-up mode, gives up with [Heard.Silence] if no speech event arrives within the window. */
    private suspend fun listenOnce(followUp: Boolean): Heard = coroutineScope {
        setState(OverlayState.Listening(""))
        val events = input.listen().buffer(Channel.UNLIMITED).produceIn(this)
        try {
            val first = if (followUp) {
                withTimeoutOrNull(followUpWindowMs) { events.receiveCatching() }
                    ?: return@coroutineScope Heard.Silence.also { input.stop() }
            } else {
                events.receiveCatching()
            }
            var event = first.getOrNull()
            while (event != null) {
                when (event) {
                    is SpeechEvent.Partial -> setState(OverlayState.Listening(event.text))
                    is SpeechEvent.Final -> return@coroutineScope if (event.text.isBlank()) {
                        Heard.Failed(SpeechErrorKind.NO_MATCH)
                    } else {
                        Heard.Text(event.text.trim())
                    }
                    is SpeechEvent.Error -> return@coroutineScope Heard.Failed(event.kind)
                }
                event = events.nextOrNull()
            }
            Heard.Failed(SpeechErrorKind.NO_MATCH)
        } finally {
            events.cancel()
        }
    }

    private suspend fun ReceiveChannel<SpeechEvent>.nextOrNull(): SpeechEvent? = receiveCatching().getOrNull()

    /** Runs the tool loop and speaks the reply. Returns false when the conversation has ended. */
    private suspend fun answer(text: String): Boolean {
        appendTranscript(Role.USER, text)
        history = history + Message(Role.USER, listOf(Part.Text(text)))
        setState(OverlayState.Thinking)
        val outcome = try {
            // Usually already done: the prefetch started when the overlay opened. Follow-ups reuse it.
            remoteTools?.await()
            // Built once per conversation: Claude rejects earlier turns' thinking blocks if the system prompt changes.
            val dynamic = dynamicSystem ?: run {
                val remoteUnavailable = remote?.status?.value == RemoteStatus.Unavailable
                SystemPrompt.dynamic(ZonedDateTime.now(clock), remoteUnavailable, memory?.await())
            }.also { dynamicSystem = it }
            loop.run(history, SystemPrompt.STATIC, dynamic, NOT_YET_CONFIRMABLE)
        } catch (e: CancellationException) {
            throw e
        } catch (e: LlmError) {
            if (e is LlmError.Unknown) Log.w(TAG, "Unknown LLM error: ${e.detail}")
            fail(e.spoken)
            return false
        } catch (e: Exception) {
            Log.e(TAG, "Tool loop failed", e)
            fail(LlmError.Unknown(e.message ?: e.javaClass.simpleName).spoken)
            return false
        }
        history = outcome.history
        say(outcome.replyText)
        return true
    }

    private suspend fun say(text: String) {
        appendTranscript(Role.ASSISTANT, text)
        setState(OverlayState.Speaking(text))
        speak(text)
    }

    /** Shows and speaks [message], leaves it on screen briefly, then closes. */
    private suspend fun fail(message: String) {
        setState(OverlayState.Error(message))
        speak(message)
        delay(ERROR_CLOSE_DELAY_MS)
        finish()
    }

    /** A text-to-speech failure must not strand the conversation, so it is logged and skipped. */
    private suspend fun speak(text: String) {
        try {
            output.speak(text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Speech output failed", e)
        }
    }

    private fun finish() {
        setState(OverlayState.Done)
        closes.trySend(Unit)
    }

    private fun setState(state: OverlayState) = _ui.update { it.copy(state = state) }

    private fun appendTranscript(role: Role, text: String) =
        _ui.update { it.copy(transcript = it.transcript + (role to text)) }

    class Factory @Inject constructor(
        private val input: Provider<SpeechInput>,
        private val output: SpeechOutput,
        private val loop: ToolLoop,
        private val clock: Clock,
        private val remote: McpToolSource,
        private val memory: MemoryRepository,
        private val extraction: ExtractionQueue,
        @ApplicationScope private val appScope: CoroutineScope,
    ) {
        fun create(scope: CoroutineScope): ConversationController = ConversationController(
            input.get(), output, loop, clock, scope,
            remote = remote,
            memorySnapshot = memory::snapshot,
            // The conversation's scope is cancelled as it ends, so the transcript is saved in the app's scope.
            onConversationEnded = { history -> appScope.launch { saveForExtraction(history) } },
        )

        private suspend fun saveForExtraction(history: List<Message>) {
            try {
                extraction.enqueue(history)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't queue the conversation for extraction", e)
            }
        }
    }

    companion object {
        /** Placeholder until spoken confirmation is wired in: nothing confirmable can run. */
        private val NOT_YET_CONFIRMABLE = ConfirmationHandler { ConfirmOutcome.No }

        /** How long an error stays on screen after it has been spoken, before the overlay closes. */
        const val ERROR_CLOSE_DELAY_MS = 1500L

        /** The first reply waits for the server's tools at most this long after the overlay opens. */
        const val REMOTE_TOOLS_DEADLINE_MS = 4000L

        const val DIDNT_CATCH_THAT = "I didn't catch that."

        fun spokenFor(kind: SpeechErrorKind): String = when (kind) {
            SpeechErrorKind.PERMISSION_DENIED -> "I need microphone permission. Open the Alfred app to allow it."
            SpeechErrorKind.NETWORK -> "I can't hear you without a connection."
            SpeechErrorKind.UNAVAILABLE -> "Speech recognition isn't available on this phone."
            else -> "Sorry, something went wrong listening."
        }

        private const val TAG = "Alfred/Conversation"
    }
}
