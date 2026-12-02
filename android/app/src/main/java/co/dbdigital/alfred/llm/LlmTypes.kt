package co.dbdigital.alfred.llm

import kotlinx.serialization.json.JsonObject

enum class Role { USER, ASSISTANT }

sealed interface Part {
    data class Text(val text: String) : Part
    data class ToolCall(val id: String, val name: String, val input: JsonObject) : Part
    data class ToolResultPart(val callId: String, val content: String, val isError: Boolean) : Part
}

/** [providerPayload] lets a provider round-trip opaque data (e.g. thinking blocks) without leaking SDK types. */
data class Message(val role: Role, val parts: List<Part>, val providerPayload: Any? = null)

data class LlmTool(val name: String, val description: String, val inputSchema: JsonObject)

data class Conversation(
    val system: String,
    val dynamicSystem: String,
    val messages: List<Message>,
    val tools: List<LlmTool>,
)

enum class StopReason { END_TURN, TOOL_USE, MAX_TOKENS, REFUSAL, OTHER }

data class LlmReply(val message: Message, val stopReason: StopReason) {
    val toolCalls: List<Part.ToolCall>
        get() = message.parts.filterIsInstance<Part.ToolCall>()

    val text: String
        get() {
            val joined = message.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.trim()
            return if (joined.isEmpty() && stopReason == StopReason.END_TURN) "Done." else joined
        }
}
