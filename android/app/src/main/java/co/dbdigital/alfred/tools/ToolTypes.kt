package co.dbdigital.alfred.tools

import kotlinx.serialization.json.JsonObject

data class ToolDefinition(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val requiresConfirmation: Boolean = false,
    val hidden: Boolean = false,
)

/** What is read back to Dan before a send. [kind] is "Text", "Email" or "Reply". */
data class Draft(
    val kind: String,
    val recipient: String,
    val subject: String?,
    val body: String,
    val readBack: String,
)

sealed interface Prepared {
    data class Ready(val draft: Draft, val args: JsonObject) : Prepared
    data class Refused(val message: String) : Prepared
}

const val MAX_SEND_CHARS = 600

object ConfirmationText {
    const val NO = "Not sent: Dan said no."
    const val UNCLEAR = "Not sent: no clear answer."
    const val INTERRUPTED = "Not sent: Dan interrupted."
    const val TOO_LONG = "That's too long to read back. Make it shorter."
    fun change(words: String) = "Not sent. Dan wants a change: $words"
}

/** Mirrors MCP CallToolResult (text parts only). */
data class ToolResult(val content: List<String>, val isError: Boolean = false)
