package co.dbdigital.alfred.speech

interface SpeechOutput {
    /**
     * Returns when the utterance ends, fails, or [stop] is called: true only when it played to the end, false when
     * it couldn't be spoken (no engine, rejected, errored) or was stopped or interrupted.
     */
    suspend fun speak(text: String): Boolean

    /** Stops any utterance in progress. */
    fun stop()
}
