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
    private val confirm: ConfirmationHandler,
    private val maxRounds: Int = 6,
) {
    /** [history] already ends with the new USER message. */
    suspend fun run(history: List<Message>, system: String, dynamicSystem: String): ToolLoopOutcome {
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
                calls.map { call -> async { execute(call, byName[call.name]) } }.awaitAll()
            }
            messages += Message(Role.USER, results)
        }
        return ToolLoopOutcome(messages, "Sorry, I couldn't finish that.")
    }

    private suspend fun execute(call: Part.ToolCall, def: ToolDefinition?): Part.ToolResultPart {
        Log.i(TAG, "Tool call ${call.name} args=${call.input}")
        val result = try {
            if (def != null && def.requiresConfirmation && !confirm.confirm(def, call.input)) {
                ToolResult(listOf("Dan declined"), isError = true)
            } else {
                registry.call(call.name, call.input)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult(listOf(e.message ?: e.javaClass.simpleName), isError = true)
        }
        val content = result.content.joinToString("\n")
        Log.i(TAG, "Tool result ${call.name} isError=${result.isError} ${content.take(200)}")
        return Part.ToolResultPart(call.id, content, result.isError)
    }

    private companion object {
        const val TAG = "Alfred/Tools"
    }
}
