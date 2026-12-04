package co.dbdigital.alfred.speech

import kotlinx.coroutines.flow.Flow

sealed interface SpeechEvent {
    data class Partial(val text: String) : SpeechEvent
    data class Final(val text: String) : SpeechEvent
    data class Error(val kind: SpeechErrorKind) : SpeechEvent

    /** The mic's loudness, reported often while listening. Only drives the overlay's waveform. */
    data class Level(val rmsDb: Float) : SpeechEvent
}

enum class SpeechErrorKind { NO_MATCH, NETWORK, PERMISSION_DENIED, BUSY, UNAVAILABLE, OTHER }

interface SpeechInput {
    /** One recognition attempt. The flow completes after a [SpeechEvent.Final] or [SpeechEvent.Error]. */
    fun listen(): Flow<SpeechEvent>

    /** Asks the active recognition (if any) to stop listening. */
    fun stop()
}
