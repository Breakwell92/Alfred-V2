package co.dbdigital.alfred.tools

sealed interface ConfirmOutcome {
    data object Yes : ConfirmOutcome
    data object No : ConfirmOutcome
    data class Change(val words: String) : ConfirmOutcome
    data object Unclear : ConfirmOutcome
    data object Interrupted : ConfirmOutcome
}

fun interface ConfirmationHandler {
    suspend fun confirm(draft: Draft): ConfirmOutcome
}
