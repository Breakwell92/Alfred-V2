package co.dbdigital.alfred.speech

interface SpeechOutput {
    /** Returns when the utterance ends, fails, or [stop] is called. */
    suspend fun speak(text: String)

    /** Stops any utterance in progress. */
    fun stop()
}
