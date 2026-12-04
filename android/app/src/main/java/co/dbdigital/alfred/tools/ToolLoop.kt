package co.dbdigital.alfred.tools

import android.util.Log
import co.dbdigital.alfred.llm.Conversation
import co.dbdigital.alfred.llm.LlmProvider
import co.dbdigital.alfred.llm.LlmTool
import co.dbdigital.alfred.llm.Message
import co.dbdigital.alfred.llm.Part
import co.dbdigital.alfred.llm.Role
import co.dbdigital.alfred.llm.StopReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

data class ToolLoopOutcome(val history: List<Message>, val replyText: String)

class ToolLoop(
    private val provider: LlmProvider,
    private val registry: ToolRegistry,
    private val maxRounds: Int = 6,
) {
    /** [history] already ends with the new USER message. */
    suspend fun run(
        history: List<Message>,
        system: String,
        dynamicSystem: String,
        confirm: ConfirmationHandler,
    ): ToolLoopOutcome {
        val definitions = registry.tools()
        val byName = definitions.associateBy { it.name }
        val llmTools = definitions.map { LlmTool(it.name, it.description, it.inputSchema) }
        val messages = history.toMutableList()

        repeat(maxRounds) {
            val reply = provider.complete(Conversation(system, dynamicSystem, messages.toList(), llmTools))
            if (reply.stopReason == StopReason.MAX_TOKENS) {
                // A truncated reply may hold unpaired tool_use blocks, which would 400 the next request.
                return ToolLoopOutcome(messages, "Sorry, that answer ran too long. Try asking more simply.")
            }
            messages += reply.message
            val calls = reply.toolCalls
            if (reply.stopReason != StopReason.TOOL_USE || calls.isEmpty()) {
                return ToolLoopOutcome(messages, reply.text)
            }
            val results = coroutineScope {
                // Fail closed: a name that wasn't offered (unknown, or hidden like preview_email) never reaches the registry.
                val plain = calls.filter { byName[it.name]?.requiresConfirmation == false }
                    .associateWith { call -> async { execute(call) } }
                // Confirmable calls run one at a time, in call order, so Dan hears one question at a time.
                val confirmed = calls.filter { byName[it.name]?.requiresConfirmation == true }
                    .associateWith { call -> executeConfirmed(call, confirm) }
                calls.map { plain[it]?.await() ?: confirmed[it] ?: notAvailable(it) }
            }
            messages += Message(Role.USER, results)
        }
        return ToolLoopOutcome(messages, "Sorry, I couldn't finish that.")
    }

    private suspend fun execute(call: Part.ToolCall): Part.ToolResultPart {
        Log.i(TAG, "Tool call ${call.name}")
        val result = try {
            registry.call(call.name, call.input)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult(listOf(e.message ?: e.javaClass.simpleName), isError = true)
        }
        return finish(call, result)
    }

    private suspend fun executeConfirmed(call: Part.ToolCall, confirm: ConfirmationHandler): Part.ToolResultPart {
        Log.i(TAG, "Confirmable tool call ${call.name}")
        val result = try {
            when (val prepared = registry.prepare(call.name, call.input)) {
                is Prepared.Refused -> ToolResult(listOf(prepared.message), isError = true)
                is Prepared.Ready ->
                    if (prepared.draft.body.length > MAX_SEND_CHARS) {
                        ToolResult(listOf(ConfirmationText.TOO_LONG), isError = true)
                    } else when (val outcome = confirm.confirm(prepared.draft)) {
                        ConfirmOutcome.Yes -> registry.callConfirmed(call.name, prepared.args)
                        ConfirmOutcome.No -> ToolResult(listOf(ConfirmationText.NO), isError = true)
                        is ConfirmOutcome.Change -> ToolResult(listOf(ConfirmationText.change(outcome.words)), isError = true)
                        ConfirmOutcome.Unclear -> ToolResult(listOf(ConfirmationText.UNCLEAR), isError = true)
                        ConfirmOutcome.Interrupted -> ToolResult(listOf(ConfirmationText.INTERRUPTED), isError = true)
                    }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult(listOf(e.message ?: e.javaClass.simpleName), isError = true)
        }
        return finish(call, result)
    }

    private fun notAvailable(call: Part.ToolCall): Part.ToolResultPart =
        finish(call, ToolResult(listOf(NOT_AVAILABLE), isError = true))

    private fun finish(call: Part.ToolCall, result: ToolResult): Part.ToolResultPart {
        // Arguments and message bodies are deliberately not logged.
        Log.i(TAG, "Tool result ${call.name} isError=${result.isError}")
        return Part.ToolResultPart(call.id, result.content.joinToString("\n"), result.isError)
    }

    private companion object {
        const val TAG = "Alfred/Tools"
        const val NOT_AVAILABLE = "That tool isn't available."
    }
}
