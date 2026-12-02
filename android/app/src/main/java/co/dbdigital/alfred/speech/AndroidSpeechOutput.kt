package co.dbdigital.alfred.speech

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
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
 * fails to initialise, [speak] returns straight away so a conversation never hangs on it.
 */
@Singleton
class AndroidSpeechOutput @Inject constructor(
    @ApplicationContext private val context: Context,
) : SpeechOutput {
    /** Completes with the ready engine, or null if it failed to initialise. Main thread only. */
    private var ready: CompletableDeferred<TextToSpeech?>? = null
    private var tts: TextToSpeech? = null
    private val pending = ConcurrentHashMap<String, CancellableContinuation<Unit>>()

    override suspend fun speak(text: String) = withContext(Dispatchers.Main.immediate) {
        val engine = withTimeoutOrNull(INIT_TIMEOUT_MS) { engine().await() }
        if (engine == null) {
            Log.w(TAG, "Text-to-speech unavailable; not speaking")
            return@withContext
        }
        val id = UUID.randomUUID().toString()
        suspendCancellableCoroutine { cont ->
            pending[id] = cont
            cont.invokeOnCancellation {
                pending.remove(id)
                engine.stop()
            }
            if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
                Log.w(TAG, "speak() was rejected")
                finish(id)
            }
        }
    }

    override fun stop() {
        tts?.stop()
        pending.keys.forEach(::finish)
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
            override fun onDone(utteranceId: String?) = finish(utteranceId)
            override fun onStop(utteranceId: String?, interrupted: Boolean) = finish(utteranceId)

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = finish(utteranceId)
            override fun onError(utteranceId: String?, errorCode: Int) = finish(utteranceId)
        })
    }

    private fun finish(utteranceId: String?) {
        val cont = utteranceId?.let { pending.remove(it) } ?: return
        if (cont.isActive) cont.resume(Unit)
    }

    private companion object {
        const val TAG = "Alfred/Speech"
        const val INIT_TIMEOUT_MS = 5_000L
    }
}
