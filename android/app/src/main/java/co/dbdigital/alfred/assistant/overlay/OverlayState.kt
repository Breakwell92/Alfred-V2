package co.dbdigital.alfred.assistant.overlay

import co.dbdigital.alfred.llm.Role

sealed interface OverlayState {
    object Idle : OverlayState
    data class Listening(val partial: String) : OverlayState
    object Thinking : OverlayState
    data class Speaking(val text: String) : OverlayState
    data class Error(val message: String) : OverlayState
    object Done : OverlayState
}

data class OverlayUi(val state: OverlayState, val transcript: List<Pair<Role, String>>)
