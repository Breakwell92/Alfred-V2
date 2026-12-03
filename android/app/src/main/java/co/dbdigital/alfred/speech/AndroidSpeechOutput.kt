package co.dbdigital.alfred.speech

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import co.dbdigital.alfred.data.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [SpeechOutput] over one app-wide [TextToSpeech], created lazily on first use. If the engine
 * fails to initialise, [speak] returns false straight away so a conversation never hangs on it.
 */
@Singleton
class AndroidSpeechOutput @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
) : SpeechOutput {
    /** Completes with the ready engine, or null if it failed to initialise. Main thread only. */
    private var ready: CompletableDeferred<TextToSpeech?>? = null
    private var tts: TextToSpeech? = null
    /** Voice currently set on the engine; null means the default UK voice. Main thread only. */
    private var appliedVoice: String? = null
    private val pending = ConcurrentHashMap<String, CancellableContinuation<Boolean>>()

    override suspend fun speak(text: String): Boolean = speakWith(text, settings.current().voiceName)

    /** Plays a short sample in [voiceName] (null = engine default) for the Settings picker. */
    suspend fun preview(voiceName: String?): Boolean = speakWith(PREVIEW_TEXT, voiceName)

    /** The engine's installed and downloadable UK English voices. Empty if TTS is unavailable. */
    suspend fun voices(): List<VoiceOption> = withContext(Dispatchers.Main.immediate) {
        val engine = withTimeoutOrNull(INIT_TIMEOUT_MS) { engine().await() }
            ?: return@withContext emptyList()
        val raw = runCatching { engine.voices.orEmpty() }.getOrDefault(emptySet())
            .filter { it.locale.language == "en" && it.locale.country == "GB" }
            .map {
                RawVoice(
                    name = it.name,
                    networkRequired = it.isNetworkConnectionRequired,
                    notInstalled = TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED in it.features.orEmpty(),
                )
            }
        voiceOptions(raw)
    }

    private suspend fun speakWith(text: String, voiceName: String?): Boolean = withContext(Dispatchers.Main.immediate) {
        val engine = withTimeoutOrNull(INIT_TIMEOUT_MS) { engine().await() }
        if (engine == null) {
            Log.w(TAG, "Text-to-speech unavailable; not speaking")
            return@withContext false
        }
        applyVoice(engine, voiceName)
        val id = UUID.randomUUID().toString()
        suspendCancellableCoroutine { cont ->
            pending[id] = cont
            cont.invokeOnCancellation {
                pending.remove(id)
                engine.stop()
            }
            if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
                Log.w(TAG, "speak() was rejected")
                finish(id, completed = false)
            }
        }
    }

    override fun stop() {
        tts?.stop()
        pending.keys.forEach { finish(it, completed = false) }
    }

    private fun engine(): CompletableDeferred<TextToSpeech?> {
        ready?.let { return it }
        val deferred = CompletableDeferred<TextToSpeech?>()
        ready = deferred
        var created: TextToSpeech? = null
        created = TextToSpeech(context) { status ->
            val engine = created
            if (status == TextToSpeech.SUCCESS && engine != null) {
                configure(engine)
                deferred.complete(engine)
            } else {
                Log.w(TAG, "Text-to-speech init failed (status $status)")
                deferred.complete(null)
            }
        }
        tts = created
        return deferred
    }

    private fun configure(engine: TextToSpeech) {
        val ukAvailable = engine.availableLanguages?.contains(Locale.UK) == true ||
            engine.isLanguageAvailable(Locale.UK) >= TextToSpeech.LANG_AVAILABLE
        if (ukAvailable) engine.language = Locale.UK else Log.i(TAG, "en-GB voice not available; using default")
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) = finish(utteranceId, completed = true)
            override fun onStop(utteranceId: String?, interrupted: Boolean) = finish(utteranceId, completed = false)

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = finish(utteranceId, completed = false)
            override fun onError(utteranceId: String?, errorCode: Int) = finish(utteranceId, completed = false)
        })
    }

    /** Selects [voiceName] if the engine has it; otherwise falls back to the default UK voice. */
    private fun applyVoice(engine: TextToSpeech, voiceName: String?) {
        if (voiceName == appliedVoice) return
        val voice: Voice? = voiceName?.let { name ->
            runCatching { engine.voices?.firstOrNull { it.name == name } }.getOrNull()
        }
        if (voice != null && engine.setVoice(voice) == TextToSpeech.SUCCESS) {
            appliedVoice = voiceName
        } else {
            if (voiceName != null) Log.w(TAG, "Voice $voiceName unavailable; using default UK voice")
            engine.language = Locale.UK
            appliedVoice = null
        }
    }

    /** Only onDone counts as [completed]; a stop, error or rejection means the utterance wasn't fully heard. */
    private fun finish(utteranceId: String?, completed: Boolean) {
        val cont = utteranceId?.let { pending.remove(it) } ?: return
        if (cont.isActive) cont.resume(completed)
    }

    private companion object {
        const val TAG = "Alfred/Speech"
        const val INIT_TIMEOUT_MS = 5_000L
        const val PREVIEW_TEXT = "Hello Dan. This is how I sound."
    }
}
