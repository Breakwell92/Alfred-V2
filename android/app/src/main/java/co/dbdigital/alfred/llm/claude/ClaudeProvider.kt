package co.dbdigital.alfred.llm.claude

import android.util.Log
import co.dbdigital.alfred.data.Effort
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
import com.anthropic.models.messages.Message as SdkMessage

/** Owns the Anthropic SDK client (one per API key); [ClaudeFactExtractor] reuses it. */
@Singleton
class ClaudeProvider @Inject constructor(
    private val settings: SettingsRepository,
) : LlmProvider {
    private val lock = Any()
    @Volatile private var strictBudget = ClaudeMapping.MAX_STRICT_TOOLS
    private var cachedKey: String? = null
    private var cachedClient: AnthropicClient? = null

    override suspend fun complete(conversation: Conversation): LlmReply {
        val current = settings.current()
        val key = current.apiKey?.takeIf { it.isNotBlank() } ?: throw LlmError.MissingApiKey
        val message = create(key, conversation, current.model, current.effort)
        val reply = ClaudeMapping.toReply(message)
        if (reply.stopReason == StopReason.REFUSAL) throw LlmError.Refused
        return reply
    }

    private suspend fun create(key: String, conversation: Conversation, model: String, effort: Effort): SdkMessage {
        var budget = strictBudget
        while (true) {
            val params = ClaudeMapping.buildParams(conversation, model, effort, budget)
            try {
                // Interruptible so cancelling the overlay aborts the blocking HTTP call.
                return runInterruptible(Dispatchers.IO) { client(key).messages().create(params) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val smaller = nextStrictBudget(budget)
                if (isGrammarTooLarge(e) && smaller != null) {
                    // The tool set's compiled grammar is over Claude's size limit: keep fewer tools strict, and
                    // remember it so later calls don't pay for the failed attempt.
                    Log.w(TAG, "Strict grammar too large with $budget strict tools; retrying with $smaller")
                    budget = smaller
                    strictBudget = smaller
                    continue
                }
                Log.w(TAG, "Claude call failed: ${e::class.simpleName}: ${e.message}", e)
                throw mapError(e)
            }
        }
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

    internal companion object {
        private const val TAG = "Alfred/Claude"

        /** Strict-tool budgets to step down through when Claude says the compiled grammar is too large. */
        private val STRICT_BUDGETS = listOf(ClaudeMapping.MAX_STRICT_TOOLS, 12, 6, 0)

        fun nextStrictBudget(current: Int): Int? = STRICT_BUDGETS.firstOrNull { it < current }

        fun isGrammarTooLarge(e: Throwable): Boolean =
            e is com.anthropic.errors.BadRequestException && e.message?.contains("grammar is too large") == true
        const val TIMEOUT_SECONDS = 30L
        const val MAX_RETRIES = 1
    }
}
