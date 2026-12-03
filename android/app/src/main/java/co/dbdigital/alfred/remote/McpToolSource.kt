package co.dbdigital.alfred.remote

import android.util.Log
import co.dbdigital.alfred.data.SettingsRepository
import co.dbdigital.alfred.tools.Draft
import co.dbdigital.alfred.tools.Prepared
import co.dbdigital.alfred.tools.READ_BACK_QUESTION
import co.dbdigital.alfred.tools.ToolDefinition
import co.dbdigital.alfred.tools.ToolResult
import co.dbdigital.alfred.tools.ToolSource
import co.dbdigital.alfred.tools.withStop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.IOException

/**
 * The Alfred server's MCP tools as a [ToolSource]. Each [prefetch] (one per overlay open) builds a
 * fresh client from the current settings and fetches the tool list in the background, so a
 * restarted server or changed settings are picked up. [listTools] never blocks: it returns the
 * last fetched list, or nothing while the server is unavailable or not configured.
 */
class McpToolSource(
    private val clientFactory: (url: String, token: String) -> McpClient,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
    private val onReminderToolUsed: () -> Unit = {},
) : ToolSource {
    override val id = ID

    private val _status = MutableStateFlow(RemoteStatus.NotConfigured)
    val status: StateFlow<RemoteStatus> = _status.asStateFlow()

    private val _usedListTool = MutableStateFlow(false)

    /** True once any remote call has been answered; cleared by [consumeUsedListTool]. */
    val usedListTool: StateFlow<Boolean> = _usedListTool.asStateFlow()

    private val lock = Any()
    private var generation = 0L
    private var fetch: Deferred<Unit>? = null
    @Volatile private var client: McpClient? = null
    @Volatile private var tools: List<ToolDefinition> = emptyList()

    /** Starts a fresh fetch of the server's tools, replacing (and closing) the previous client. */
    fun prefetch() {
        val next: Deferred<Unit>
        val previousFetch: Deferred<Unit>?
        val previousClient: McpClient?
        synchronized(lock) {
            val gen = ++generation
            next = scope.async(start = CoroutineStart.LAZY) { load(gen) }
            previousFetch = fetch
            previousClient = client
            fetch = next
            client = null
            tools = emptyList()
        }
        previousFetch?.cancel()
        previousClient?.let { old -> scope.launch { old.close() } }
        next.start()
    }

    /**
     * Waits up to [deadlineMs] for the current fetch and returns its tools. If the fetch is still
     * running at the deadline, the server counts as unavailable for now (a late answer still
     * brings the tools back for later turns).
     */
    suspend fun awaitTools(deadlineMs: Long): List<ToolDefinition> {
        val current = synchronized(lock) { fetch } ?: return listTools()
        val finished = try {
            withTimeoutOrNull(deadlineMs) { current.await() } != null
        } catch (e: CancellationException) {
            // A newer prefetch replaced this one; only rethrow if we ourselves were cancelled.
            currentCoroutineContext().ensureActive()
            return listTools()
        }
        if (!finished) {
            synchronized(lock) {
                if (fetch === current && !current.isCompleted) _status.value = RemoteStatus.Unavailable
            }
            Log.w(TAG, "Server tools not ready after ${deadlineMs}ms")
        }
        return listTools()
    }

    override suspend fun listTools(): List<ToolDefinition> =
        if (_status.value == RemoteStatus.Ok) tools else emptyList()

    override suspend fun callTool(name: String, args: JsonObject): ToolResult {
        val c = client ?: return NO_ANSWER
        return try {
            withTimeout(CALL_TIMEOUT_MS) { c.callTool(name, args) }.also { result ->
                _usedListTool.value = true
                if (!result.isError && name in REMINDER_WRITE_TOOLS) onReminderToolUsed()
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive() // an outer timeout, not ours
            Log.w(TAG, "Server call $name timed out")
            NO_ANSWER
        } catch (e: McpAuthException) {
            Log.w(TAG, "Server rejected the token on $name")
            _status.value = RemoteStatus.Unavailable
            TOKEN_REJECTED
        } catch (e: IOException) {
            Log.w(TAG, "Server call $name failed: ${e.message}")
            NO_ANSWER
        }
    }

    /**
     * Asks the server's hidden `preview_email` tool how [name] would send with [args]. The read-back is
     * built from the server's resolved recipient, subject and body. Any failure means nothing is sent.
     * Never logs the args, preview or body.
     */
    override suspend fun prepare(name: String, args: JsonObject): Prepared {
        val c = client ?: return UNREACHABLE
        val result = try {
            withTimeout(CALL_TIMEOUT_MS) {
                c.callTool(PREVIEW_TOOL, buildJsonObject {
                    put("tool", name)
                    put("args", args)
                })
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Server preview timed out")
            return UNREACHABLE
        } catch (e: IOException) {
            Log.w(TAG, "Server preview failed: ${e.javaClass.simpleName}")
            return UNREACHABLE
        }
        val text = result.content.joinToString("\n")
        if (result.isError) return Prepared.Refused(text.ifBlank { UNREACHABLE.message })
        val json = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (e: SerializationException) {
            null
        }
        val kind = json?.str("kind")
        val recipient = json?.str("recipient")
        val body = json?.str("body")
        if (kind == null || recipient == null || body == null) return UNREACHABLE
        val subject = json.str("subject")
        return Prepared.Ready(Draft(kind, recipient, subject, body, emailReadBack(kind, recipient, subject, body)), args)
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    /** Returns whether a remote call was answered since the last consume, and clears the flag. */
    fun consumeUsedListTool(): Boolean = _usedListTool.getAndUpdate { false }

    /** Fetches tools for generation [gen]; results from a superseded generation are discarded. */
    private suspend fun load(gen: Long) {
        var created: McpClient? = null
        try {
            val s = settings.current()
            val url = s.serverUrl
            val token = s.serverToken
            if (url.isNullOrBlank() || token.isNullOrBlank()) {
                publish(gen, RemoteStatus.NotConfigured)
                return
            }
            val c = clientFactory(url, token)
            created = c
            val list = withTimeout(CALL_TIMEOUT_MS) { c.listTools() }
            val kept = synchronized(lock) {
                if (generation != gen) return@synchronized false
                client = c
                tools = list
                _status.value = RemoteStatus.Ok
                true
            }
            if (kept) {
                Log.i(TAG, "Server tools: ${list.joinToString { t -> t.name }}")
                created = null
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Server tool list timed out")
            publish(gen, RemoteStatus.Unavailable)
        } catch (e: CancellationException) {
            throw e
        } catch (e: McpAuthException) {
            Log.w(TAG, "Server rejected the token")
            publish(gen, RemoteStatus.Unavailable)
        } catch (e: Exception) {
            // IOException in practice; anything else (a malformed URL, say) also means no tools.
            Log.w(TAG, "Server unreachable: ${e.javaClass.simpleName}: ${e.message}")
            publish(gen, RemoteStatus.Unavailable)
        } finally {
            created?.let { c -> withContext(NonCancellable) { c.close() } }
        }
    }

    private fun publish(gen: Long, status: RemoteStatus) = synchronized(lock) {
        if (generation == gen) _status.value = status
    }

    companion object {
        const val ID = "server"
        const val CALL_TIMEOUT_MS = 10_000L
        val NO_ANSWER = ToolResult(listOf("The Alfred server didn't answer."), isError = true)
        val TOKEN_REJECTED =
            ToolResult(listOf("The Alfred server rejected Alfred's token. Check it in Settings."), isError = true)
        private const val PREVIEW_TOOL = "preview_email"
        private val UNREACHABLE = Prepared.Refused("I couldn't reach the server, so I haven't sent it.")
        private const val TAG = "Alfred/Remote"

        /** Server tools that change reminders; the phone syncs straight after one so it can plan the alarm. */
        private val REMINDER_WRITE_TOOLS = setOf("add_reminder", "cancel_reminder", "snooze_reminder")
    }
}

/** Longest display name or subject spoken in a read-back; the draft card still shows them in full. */
private const val SPOKEN_FIELD_MAX = 120

private val NAMED_ADDRESS = Regex("^(.*?)\\s*<([^<>]+)>$")

private fun capped(s: String) = if (s.length <= SPOKEN_FIELD_MAX) s else s.take(SPOKEN_FIELD_MAX).trimEnd() + "…"

/**
 * The spoken read-back for an email or reply: "Name, address" (not "Name <address>"), the subject only when
 * there is one, then the whole body. Display name and subject are capped at [SPOKEN_FIELD_MAX] characters.
 */
internal fun emailReadBack(kind: String, recipient: String, subject: String?, body: String): String {
    val who = NAMED_ADDRESS.find(recipient.trim())?.let { m ->
        val name = m.groupValues[1].trim().trim('"').trim()
        val address = m.groupValues[2].trim()
        if (name.isEmpty()) address else "${capped(name)}, $address"
    } ?: recipient.trim()
    val lead = if (kind == "Reply") "Reply to" else kind
    val about = subject?.trim()?.takeIf { it.isNotEmpty() }?.let { ", subject ${capped(it)}" }.orEmpty()
    return "$lead $who$about: ${withStop(body)} $READ_BACK_QUESTION"
}
