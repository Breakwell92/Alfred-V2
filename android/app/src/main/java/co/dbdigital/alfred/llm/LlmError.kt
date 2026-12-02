package co.dbdigital.alfred.llm

sealed class LlmError(val spoken: String) : Exception(spoken) {
    data object MissingApiKey : LlmError("I need an API key. Open the Alfred app to add one.")
    data object Network : LlmError("I can't reach Claude right now.")
    data object Auth : LlmError("My API key isn't working. Check it in the Alfred app.")
    data object RateLimited : LlmError("I'm being rate limited. Try again in a moment.")
    data object Overloaded : LlmError("Claude is busy right now. Try again shortly.")
    data object Refused : LlmError("I can't help with that one.")
    data class Unknown(val detail: String) : LlmError("Something went wrong talking to Claude.")
}
