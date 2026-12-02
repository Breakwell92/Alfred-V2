package co.dbdigital.alfred.llm.claude

import android.util.Log
import co.dbdigital.alfred.data.SettingsRepository
import co.dbdigital.alfred.lists.FactEntity
import co.dbdigital.alfred.lists.PersonEntity
import co.dbdigital.alfred.llm.LlmError
import co.dbdigital.alfred.memory.ExtractedFact
import co.dbdigital.alfred.memory.ExtractionFailed
import co.dbdigital.alfred.memory.ExtractionPrompt
import co.dbdigital.alfred.memory.FactExtractor
import co.dbdigital.alfred.memory.parseExtractedFacts
import com.anthropic.core.jsonMapper
import com.anthropic.models.messages.JsonOutputFormat
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.Message as SdkMessage
import com.anthropic.models.messages.StopReason as SdkStopReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import javax.inject.Inject
import javax.inject.Singleton

/** The extraction request and reply, kept pure for tests. */
object ClaudeExtraction {
    const val MODEL = "claude-haiku-5-5"
    const val MAX_TOKENS = 4096L

    private val mapper = jsonMapper()

    private val schema: JsonOutputFormat.Schema = mapper.readValue(
        """
        {"type":"object",
         "properties":{"facts":{"type":"array","items":{"type":"object",
           "properties":{"key":{"type":"string"},"value":{"type":"string"},"person":{"type":"string"}},
           "required":["key","value"],"additionalProperties":false}}},
         "required":["facts"],"additionalProperties":false}
        """.trimIndent(),
        JsonOutputFormat.Schema::class.java,
    )

    /**
     * Low effort keeps Haiku's default (adaptive) thinking short, since thinking counts toward
     * [MAX_TOKENS]; no temperature. The reply is constrained to `{ facts: [{ key, value, person? }] }`.
     */
    fun buildParams(system: String, user: String): MessageCreateParams = MessageCreateParams.builder()
        .model(MODEL)
        .maxTokens(MAX_TOKENS)
        .system(system)
        .addUserMessage(user)
        .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).format(JsonOutputFormat.of(schema)).build())
        .build()

    /** The reply's text, checking the stop reason first: a refusal or a cut-off reply is a failed attempt. */
    fun replyText(message: SdkMessage): String {
        when (message.stopReason().orElse(null)) {
            SdkStopReason.REFUSAL -> throw ExtractionFailed("Extraction refused")
            SdkStopReason.MAX_TOKENS -> throw ExtractionFailed("Extraction hit max_tokens")
            else -> Unit
        }
        return message.content().mapNotNull { block -> block.text().orElse(null)?.text() }.joinToString("")
    }
}

/** Extracts facts with Claude Haiku through [ClaudeProvider]'s cached client. */
@Singleton
class ClaudeFactExtractor @Inject constructor(
    private val settings: SettingsRepository,
    private val provider: ClaudeProvider,
) : FactExtractor {
    override suspend fun extract(transcript: String, existing: List<FactEntity>, people: List<PersonEntity>): List<ExtractedFact> {
        val key = settings.current().apiKey?.takeIf { it.isNotBlank() } ?: throw LlmError.MissingApiKey
        val params = ClaudeExtraction.buildParams(
            ExtractionPrompt.SYSTEM,
            ExtractionPrompt.userContent(transcript, existing, people),
        )
        val message = try {
            runInterruptible(Dispatchers.IO) { provider.client(key).messages().create(params) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Extraction call failed: ${e::class.simpleName}")
            throw mapError(e)
        }
        return parseExtractedFacts(ClaudeExtraction.replyText(message))
    }

    private companion object {
        const val TAG = "Alfred/Memory"
    }
}
