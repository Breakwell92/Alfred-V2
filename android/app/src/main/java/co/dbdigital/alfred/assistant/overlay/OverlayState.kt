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

/**
 * [draft] is the message being confirmed; shown on the card while Alfred reads it back and waits for an answer.
 * [level] is the mic's loudness while listening, 0..1 (see [levelFromRms]); 0 otherwise.
 */
data class OverlayUi(
    val state: OverlayState,
    val transcript: List<Pair<Role, String>>,
    val draft: Draft? = null,
    val level: Float = 0f,
)

/** Maps the recogniser's RMS (dB) to 0..1, linearly from [QUIET_DB] (silence) to [LOUD_DB] (speech), clamped. */
fun levelFromRms(rmsDb: Float): Float = ((rmsDb - QUIET_DB) / (LOUD_DB - QUIET_DB)).coerceIn(0f, 1f)

private const val QUIET_DB = -2f
private const val LOUD_DB = 10f

/**
 * The transcript around the turn on screen: [earlier] turns scroll above it, [question] is Dan's latest words
 * (null before he has said anything) and [since] is what Alfred has said after them, oldest first.
 */
data class TranscriptSplit(val earlier: List<Pair<Role, String>>, val question: String?, val since: List<String>)

fun splitTranscript(transcript: List<Pair<Role, String>>): TranscriptSplit {
    val last = transcript.indexOfLast { it.first == Role.USER }
    if (last < 0) return TranscriptSplit(emptyList(), null, transcript.map { it.second })
    return TranscriptSplit(transcript.take(last), transcript[last].second, transcript.drop(last + 1).map { it.second })
}
