package co.dbdigital.alfred.speech

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn

/**
 * [SpeechInput] over the platform [SpeechRecognizer]. The recogniser is created, driven and
 * destroyed on the main thread, one per [listen].
 *
 * Alfred declares its own (stub) recognition service, which the system makes the default
 * recogniser while Alfred is the default assistant. So the recogniser is bound explicitly to
 * another installed recognition service, preferring Google's.
 */
class AndroidSpeechInput @Inject constructor(
    @ApplicationContext private val context: Context,
) : SpeechInput {
    private val main = Handler(Looper.getMainLooper())

    /** Main thread only. */
    private var current: SpeechRecognizer? = null

    override fun listen(): Flow<SpeechEvent> = callbackFlow {
        // Recognisers report a missing mic permission inconsistently (often ERROR_CLIENT or
        // ERROR_AUDIO), so check it ourselves before creating one.
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "RECORD_AUDIO not granted")
            trySend(SpeechEvent.Error(SpeechErrorKind.PERMISSION_DENIED))
            close()
            return@callbackFlow
        }
        val service = recognitionService()
        if (service == null || !SpeechRecognizer.isRecognitionAvailable(context)) {
            Log.w(TAG, "No usable speech recognition service")
            trySend(SpeechEvent.Error(SpeechErrorKind.UNAVAILABLE))
            close()
            return@callbackFlow
        }
        val recognizer = SpeechRecognizer.createSpeechRecognizer(context, service)
        current = recognizer
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onPartialResults(partialResults: Bundle?) {
                firstResult(partialResults)?.let { trySend(SpeechEvent.Partial(it)) }
            }

            override fun onResults(results: Bundle?) {
                trySend(SpeechEvent.Final(firstResult(results).orEmpty()))
                close()
            }

            override fun onError(error: Int) {
                Log.i(TAG, "Recogniser error $error")
                trySend(SpeechEvent.Error(errorKind(error)))
                close()
            }

            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) {
                trySend(SpeechEvent.Level(rmsdB))
            }
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        recognizer.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, LANGUAGE)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true),
        )
        awaitClose {
            if (current === recognizer) current = null
            recognizer.destroy()
        }
    }.flowOn(Dispatchers.Main.immediate)

    override fun stop() {
        main.post { current?.stopListening() }
    }

    /** An installed recognition service other than Alfred's own stub; Google's if present. */
    private fun recognitionService(): ComponentName? {
        val services = context.packageManager
            .queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .mapNotNull { it.serviceInfo }
            .filter { it.packageName != context.packageName }
            .map { ComponentName(it.packageName, it.name) }
        return services.firstOrNull { it.packageName in PREFERRED_PACKAGES } ?: services.firstOrNull()
    }

    private fun firstResult(bundle: Bundle?): String? =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    private fun errorKind(error: Int): SpeechErrorKind = when (error) {
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> SpeechErrorKind.NO_MATCH
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
        SpeechRecognizer.ERROR_SERVER -> SpeechErrorKind.NETWORK
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> SpeechErrorKind.PERMISSION_DENIED
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> SpeechErrorKind.BUSY
        else -> SpeechErrorKind.OTHER
    }

    private companion object {
        const val TAG = "Alfred/Speech"
        const val LANGUAGE = "en-GB"
        val PREFERRED_PACKAGES = setOf("com.google.android.googlequicksearchbox", "com.google.android.as")
    }
}
