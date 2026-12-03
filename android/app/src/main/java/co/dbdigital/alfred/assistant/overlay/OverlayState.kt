package co.dbdigital.alfred.assistant.overlay

import co.dbdigital.alfred.llm.Role
import co.dbdigital.alfred.tools.Draft

sealed interface OverlayState {
    object Idle : OverlayState
    data class Listening(val partial: String) : OverlayState
    object Thinking : OverlayState
    data class Speaking(val text: String) : OverlayState
    data class Error(val message: String) : OverlayState
    object Done : OverlayState
}

/** [draft] is the message being confirmed; shown on the card while Alfred reads it back and waits for an answer. */
data class OverlayUi(val state: OverlayState, val transcript: List<Pair<Role, String>>, val draft: Draft? = null)
