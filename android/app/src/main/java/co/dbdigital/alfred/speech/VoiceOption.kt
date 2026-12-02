package co.dbdigital.alfred.speech

/** A TextToSpeech voice as the engine reports it, without Android types. */
data class RawVoice(val name: String, val networkRequired: Boolean, val notInstalled: Boolean)

/** A voice Dan can pick in Settings. [name] is the engine's id; [label] is what he sees. */
data class VoiceOption(val name: String, val label: String)

/** Engine voice ids are cryptic, so number them in a stable (name) order and flag the caveats. */
fun voiceOptions(voices: List<RawVoice>): List<VoiceOption> =
    voices.sortedBy { it.name }.mapIndexed { i, v ->
        val note = when {
            v.notInstalled -> " (needs download)"
            v.networkRequired -> " (online)"
            else -> ""
        }
        VoiceOption(v.name, "UK voice ${i + 1}$note")
    }
