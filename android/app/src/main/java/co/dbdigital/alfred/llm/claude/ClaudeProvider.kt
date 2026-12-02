package co.dbdigital.alfred.llm.claude

import android.util.Log
import co.dbdigital.alfred.data.SettingsRepository
import co.dbdigital.alfred.llm.Conversation
import co.dbdigital.alfred.llm.LlmError
import co.dbdigital.alfred.llm.LlmProvider
import co.dbdigital.alfred.llm.LlmReply
import co.dbdigital.alfred.llm.StopReason
import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.time.Duration
import javax.inject.Inject
import javax.inject.Singleton

/** Owns the Anthropic SDK client (one per API key); [ClaudeFactExtractor] reuses it. */
@Singleton
class ClaudeProvider @Inject constructor(
    private val settings: SettingsRepository,
) : LlmProvider {
    private val lock = Any()
    private var cachedKey: String? = null
    private var cachedClient: AnthropicClient? = null

    override suspend fun complete(conversation: Conversation): LlmReply {
        val current = settings.current()
        val key = current.apiKey?.takeIf { it.isNotBlank() } ?: throw LlmError.MissingApiKey
        val params = ClaudeMapping.buildParams(conversation, current.model, current.effort)
        val message = try {
            // Interruptible so cancelling the overlay aborts the blocking HTTP call.
            runInterruptible(Dispatchers.IO) { client(key).messages().create(params) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Claude call failed: ${e::class.simpleName}: ${e.message}", e)
            throw mapError(e)
        }
        val reply = ClaudeMapping.toReply(message)
        if (reply.stopReason == StopReason.REFUSAL) throw LlmError.Refused
        return reply
    }

    /** Cached per key; rebuilt (and the old one closed) when the key changes. Shared with [ClaudeFactExtractor]. */
    internal fun client(key: String): AnthropicClient = synchronized(lock) {
        cachedClient?.takeIf { cachedKey == key } ?: run {
            cachedClient?.close()
            AnthropicOkHttpClient.builder().apiKey(key)
                .timeout(Duration.ofSeconds(TIMEOUT_SECONDS)).maxRetries(MAX_RETRIES).build().also {
                cachedClient = it
                cachedKey = key
            }
        }
    }

    private companion object {
        const val TAG = "Alfred/Claude"
        const val TIMEOUT_SECONDS = 30L
        const val MAX_RETRIES = 1
    }
}
