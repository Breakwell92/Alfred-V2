package co.dbdigital.alfred.remote

import co.dbdigital.alfred.tools.ToolDefinition
import co.dbdigital.alfred.tools.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.concurrent.atomic.AtomicLong

/**
 * Minimal hand-written MCP client over streamable HTTP (JSON-RPC 2.0), chosen over the
 * Kotlin SDK to avoid its dependency stack. Handles the stateful session handshake,
 * JSON or SSE response bodies, and re-initialises once if the server lost the session.
 */
class HttpMcpClient(
    baseUrl: String,
    private val token: String,
    private val http: OkHttpClient,
) : McpClient {
    private val endpoint = baseUrl.trimEnd('/') + "/mcp"
    private val ids = AtomicLong(0)
    private val initLock = Mutex()

    @Volatile private var sessionId: String? = null
    @Volatile private var initialised = false

    override suspend fun listTools(): List<ToolDefinition> {
        val result = request("tools/list", JsonObject(emptyMap()))
        val tools = result["tools"] as? JsonArray ?: throw McpException("tools/list returned no tools")
        return tools.mapNotNull { el ->
            val t = el as? JsonObject ?: return@mapNotNull null
            val name = t.string("name") ?: return@mapNotNull null
            ToolDefinition(
                name = name,
                description = t.string("description").orEmpty(),
                inputSchema = t["inputSchema"] as? JsonObject ?: JsonObject(mapOf("type" to JsonPrimitive("object"))),
            )
        }
    }

    override suspend fun callTool(name: String, args: JsonObject): ToolResult {
        val result = request("tools/call", buildJsonObject {
            put("name", name)
            put("arguments", args)
        })
        val texts = (result["content"] as? JsonArray).orEmpty().mapNotNull { part ->
            val p = part as? JsonObject ?: return@mapNotNull null
            if (p.string("type") == "text") p.string("text") else null
        }
        val isError = (result["isError"] as? JsonPrimitive)?.booleanOrNull ?: false
        return ToolResult(texts, isError)
    }

    override suspend fun close() {
        val session = sessionId ?: return
        initLock.withLock {
            sessionId = null
            initialised = false
        }
        withContext(Dispatchers.IO) {
            runCatching {
                http.newCall(baseRequest(session).delete().build()).execute().close()
            }
        }
    }

    /** Sends a request, initialising first if needed; retries once on a lost session. */
    private suspend fun request(method: String, params: JsonObject): JsonObject {
        val session = ensureInitialised()
        return try {
            rpc(method, params, session)
        } catch (e: SessionLostException) {
            initLock.withLock {
                // Another caller may already have re-initialised.
                if (sessionId == session) initialised = false
            }
            rpc(method, params, ensureInitialised())
        }
    }

    private suspend fun ensureInitialised(): String? = initLock.withLock {
        if (!initialised) {
            sessionId = null
            initialise()
            initialised = true
        }
        sessionId
    }

    private suspend fun initialise() {
        rpc("initialize", buildJsonObject {
            put("protocolVersion", PROTOCOL_VERSION)
            putJsonObject("capabilities") {}
            putJsonObject("clientInfo") {
                put("name", "alfred-android")
                put("version", "0.1.0")
            }
        }, session = null, captureSession = true)
        notify("notifications/initialized", sessionId)
    }

    private suspend fun notify(method: String, session: String?) = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
        }
        http.newCall(post(body, session)).execute().use { res -> checkStatus(res, session) }
    }

    private suspend fun rpc(
        method: String,
        params: JsonObject,
        session: String?,
        captureSession: Boolean = false,
    ): JsonObject = withContext(Dispatchers.IO) {
        val id = ids.getAndIncrement()
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }
        http.newCall(post(body, session)).execute().use { res ->
            checkStatus(res, session)
            if (captureSession) sessionId = res.header(SESSION_HEADER)
            val message = readReply(res, id)
            (message["error"] as? JsonObject)?.let { err ->
                val code = (err["code"] as? JsonPrimitive)?.intOrNull
                throw McpException("MCP error${code?.let { " $it" } ?: ""}: ${err.string("message") ?: err}")
            }
            message["result"] as? JsonObject ?: throw McpException("No result for $method")
        }
    }

    private fun checkStatus(res: Response, session: String?) {
        if (res.isSuccessful) return
        if (res.code == 401) throw McpAuthException()
        if (session != null) {
            if (res.code == 404) throw SessionLostException()
            if (res.code == 400) {
                val text = res.peekBody(4096).string()
                if (text.contains("session", ignoreCase = true)) throw SessionLostException()
            }
        }
        throw McpException("Server returned HTTP ${res.code}")
    }

    /** Finds the JSON-RPC response with [id] in a JSON or SSE body. */
    private fun readReply(res: Response, id: Long): JsonObject {
        val body = res.body ?: throw McpException("Empty response")
        val contentType = res.header("Content-Type").orEmpty()
        if (contentType.startsWith("text/event-stream")) {
            val source = body.source()
            val data = StringBuilder()
            while (true) {
                val line = source.readUtf8Line()
                if (line == null || line.isEmpty()) {
                    if (data.isNotEmpty()) {
                        val msg = parse(data.toString())
                        if (msg != null && msg.matchesId(id)) return msg
                        data.clear()
                    }
                    if (line == null) break
                    continue
                }
                if (line.startsWith("data:")) {
                    if (data.isNotEmpty()) data.append('\n')
                    data.append(line.removePrefix("data:").removePrefix(" "))
                }
            }
            throw McpException("No reply in event stream")
        }
        return parse(body.string())?.takeIf { it.matchesId(id) }
            ?: throw McpException("Unexpected response body")
    }

    private fun parse(text: String): JsonObject? = try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (e: SerializationException) {
        null
    }

    private fun JsonObject.matchesId(id: Long): Boolean =
        (this["id"] as? JsonPrimitive)?.longOrNull == id

    private fun post(body: JsonObject, session: String?): Request =
        baseRequest(session).post(body.toString().toRequestBody(JSON)).build()

    private fun baseRequest(session: String?): Request.Builder = Request.Builder()
        .url(endpoint)
        .header("Authorization", "Bearer $token")
        .header("Accept", "application/json, text/event-stream")
        .apply { if (session != null) header(SESSION_HEADER, session) }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private class SessionLostException : Exception()

    private companion object {
        const val PROTOCOL_VERSION = "2025-06-18"
        const val SESSION_HEADER = "Mcp-Session-Id"
        val JSON = "application/json".toMediaType()
    }
}
