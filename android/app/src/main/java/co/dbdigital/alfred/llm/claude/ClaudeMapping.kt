package co.dbdigital.alfred.llm.claude

import android.util.Log
import co.dbdigital.alfred.data.Effort
import co.dbdigital.alfred.llm.Conversation
import co.dbdigital.alfred.llm.LlmReply
import co.dbdigital.alfred.llm.LlmTool
import co.dbdigital.alfred.llm.Message
import co.dbdigital.alfred.llm.Part
import co.dbdigital.alfred.llm.Role
import co.dbdigital.alfred.llm.StopReason
import com.anthropic.core.JsonValue
import com.anthropic.core.jsonMapper
import com.anthropic.errors.AnthropicInvalidDataException
import com.anthropic.models.messages.CacheControlEphemeral
import com.anthropic.models.messages.ContentBlock
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.MessageParam
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.TextBlockParam
import com.anthropic.models.messages.Tool
import com.anthropic.models.messages.ToolResultBlockParam
import com.anthropic.models.messages.ToolUseBlockParam
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import com.anthropic.models.messages.Message as SdkMessage
import com.anthropic.models.messages.StopReason as SdkStopReason

/** Pure mapping between Alfred's provider-neutral types and the Anthropic Messages API. */
object ClaudeMapping {
    const val MAX_TOKENS = 4096L
    const val FALLBACK_BETA = "server-side-fallback-2026-07-01"

    /** Claude's structured-output limits per request: more strict tools or optional parameters than this is a 400. */
    const val MAX_STRICT_TOOLS = 20
    const val MAX_STRICT_OPTIONAL_PARAMS = 24
    private val READ_ONLY_PREFIXES = listOf("list_", "recall_", "find_", "upcoming_", "read_")
    private val SEND_PREFIXES = listOf("send_", "reply_")

    /** The server's reachability check is for the app, not for Claude. */
    private val EXCLUDED_TOOLS = setOf("ping", "server_ping")
    private const val TAG = "Alfred/Claude"

    private val mapper = jsonMapper()

    /**
     * No `thinking` (adaptive by default), no `tool_choice` (auto) and no `temperature`:
     * claude-opus-5-5 rejects forced tool choice, `thinking: disabled` and `temperature`.
     */
    fun buildParams(
        conv: Conversation,
        model: String,
        effort: Effort,
        maxStrictTools: Int = MAX_STRICT_TOOLS,
    ): MessageCreateParams {
        val builder = MessageCreateParams.builder()
            .model(model)
            .maxTokens(MAX_TOKENS)
            .system(MessageCreateParams.System.ofTextBlockParams(systemBlocks(conv)))
            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.of(effort.wire)).build())
            .messages(conv.messages.map(::toParam))
            // Refusal fallback: the stable builder has no `fallbacks` field, so send the beta header and body property raw.
            .putAdditionalHeader("anthropic-beta", FALLBACK_BETA)
            .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
        val tools = conv.tools.filterNot { it.name in EXCLUDED_TOOLS }
        val strict = strictToolNames(tools, maxStrictTools)
        tools.forEach { builder.addTool(toTool(it, it.name in strict)) }
        return builder.build()
    }

    fun toReply(msg: SdkMessage): LlmReply {
        val content = msg.content()
        val parts = content.mapNotNull { block ->
            when {
                block.isText() -> Part.Text(block.text().get().text())
                block.isToolUse() -> block.toolUse().get().let { Part.ToolCall(it.id(), it.name(), toJsonObject(it._input())) }
                else -> null
            }
        }
        return LlmReply(Message(Role.ASSISTANT, parts, providerPayload = content), toStopReason(msg.stopReason().orElse(null)))
    }

    private fun systemBlocks(conv: Conversation): List<TextBlockParam> = buildList {
        add(TextBlockParam.builder().text(conv.system).cacheControl(CacheControlEphemeral.builder().build()).build())
        if (conv.dynamicSystem.isNotBlank()) add(TextBlockParam.builder().text(conv.dynamicSystem).build())
    }

    private fun toParam(message: Message): MessageParam {
        val payload = message.providerPayload
        if (message.role == Role.ASSISTANT && payload is List<*> && payload.all { it is ContentBlock }) {
            return MessageParam.ofAssistantOfContentBlockParams(payload.map { replay(it as ContentBlock) })
        }
        val blocks = message.parts.map(::toBlockParam)
        return when (message.role) {
            Role.USER -> MessageParam.ofUserOfContentBlockParams(blocks)
            Role.ASSISTANT -> MessageParam.ofAssistantOfContentBlockParams(blocks)
        }
    }

    /** Replays a response block unchanged (thinking signatures included). Blocks the stable SDK doesn't model go back as raw JSON. */
    private fun replay(block: ContentBlock): ContentBlockParam = try {
        block.toParam()
    } catch (e: AnthropicInvalidDataException) {
        block._json().orElseThrow { e }.convert(ContentBlockParam::class.java) ?: throw e
    }

    private fun toBlockParam(part: Part): ContentBlockParam = when (part) {
        is Part.Text -> ContentBlockParam.ofText(TextBlockParam.builder().text(part.text).build())
        is Part.ToolCall -> ContentBlockParam.ofToolUse(
            ToolUseBlockParam.builder()
                .id(part.id)
                .name(part.name)
                .input(mapper.readValue(part.input.toString(), ToolUseBlockParam.Input::class.java))
                .build(),
        )
        is Part.ToolResultPart -> ContentBlockParam.ofToolResult(
            ToolResultBlockParam.builder()
                .toolUseId(part.callId)
                .content(part.content)
                .isError(part.isError)
                .build(),
        )
    }

    /**
     * Tools with no parameters gain nothing from strict mode, so only tools with at least one property are strict.
     * If that still breaks Claude's limits, strict is dropped from read-only tools first (names starting `list_`,
     * `recall_`, `find_`, `upcoming_` or `read_`: a wrong argument there is harmless), then from the tools with the most
     * optional parameters.
     */
    internal fun strictToolNames(tools: List<LlmTool>, maxTools: Int = MAX_STRICT_TOOLS): Set<String> {
        val candidates = tools.filter { propertyNames(it).isNotEmpty() }.toMutableList()
        fun optionalTotal() = candidates.sumOf(::optionalCount)
        if (candidates.size <= maxTools && optionalTotal() <= MAX_STRICT_OPTIONAL_PARAMS) {
            return candidates.mapTo(LinkedHashSet()) { it.name }
        }
        // Stable sort keeps the original order among ties, so the result is deterministic.
        // Sending tools keep strict longest: their arguments become a message someone else receives.
        val dropOrder = candidates.sortedWith(
            compareByDescending<LlmTool> { isReadOnly(it) }
                .thenBy { isSend(it) }
                .thenByDescending(::optionalCount),
        )
        val dropped = mutableListOf<String>()
        for (tool in dropOrder) {
            if (candidates.size <= maxTools && optionalTotal() <= MAX_STRICT_OPTIONAL_PARAMS) break
            candidates.remove(tool)
            dropped += tool.name
        }
        Log.w(TAG, "Strict tool limits exceeded: sending ${dropped.joinToString()} without strict")
        return candidates.mapTo(LinkedHashSet()) { it.name }
    }

    private fun isReadOnly(tool: LlmTool): Boolean = READ_ONLY_PREFIXES.any { tool.name.startsWith(it) }

    private fun isSend(tool: LlmTool): Boolean = SEND_PREFIXES.any { tool.name.startsWith(it) }

    private fun propertyNames(tool: LlmTool): Set<String> =
        (tool.inputSchema["properties"] as? JsonObject)?.keys ?: emptySet()

    private fun optionalCount(tool: LlmTool): Int {
        val required = (tool.inputSchema["required"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet() ?: emptySet()
        return (propertyNames(tool) - required).size
    }

    private fun toTool(tool: LlmTool, strict: Boolean): Tool {
        val schema = mapper.readValue(requiredFirst(tool.inputSchema).toString(), Tool.InputSchema::class.java)
            .toBuilder()
            .putAdditionalProperty("additionalProperties", JsonValue.from(false))
            .build()
        return Tool.builder()
            .name(tool.name)
            .description(tool.description)
            .inputSchema(schema)
            .apply { if (strict) strict(true) }
            .build()
    }

    /**
     * Strict mode makes Claude write properties in the order the schema lists them, and the server lists them
     * alphabetically. A required `name` after an optional `birthday` meant Claude, writing the name first, could
     * never add the birthday. Required properties go first (in `required` order), then the rest as they were.
     */
    internal fun requiredFirst(schema: JsonObject): JsonObject {
        val props = schema["properties"] as? JsonObject ?: return schema
        val required = (schema["required"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.filter { it in props } ?: return schema
        val ordered = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
        required.forEach { ordered[it] = props.getValue(it) }
        props.forEach { (k, v) -> if (k !in ordered) ordered[k] = v }
        return JsonObject(LinkedHashMap(schema).apply { put("properties", JsonObject(ordered)) })
    }

    private fun toJsonObject(value: JsonValue): JsonObject =
        Json.parseToJsonElement(mapper.writeValueAsString(value)).jsonObject

    private fun toStopReason(reason: SdkStopReason?): StopReason = when (reason) {
        SdkStopReason.END_TURN -> StopReason.END_TURN
        SdkStopReason.TOOL_USE -> StopReason.TOOL_USE
        SdkStopReason.MAX_TOKENS -> StopReason.MAX_TOKENS
        SdkStopReason.REFUSAL -> StopReason.REFUSAL
        else -> StopReason.OTHER
    }
}
