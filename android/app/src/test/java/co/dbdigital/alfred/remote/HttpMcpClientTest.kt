package co.dbdigital.alfred.remote

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class HttpMcpClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: HttpMcpClient

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        client = HttpMcpClient(server.url("/").toString().trimEnd('/'), "tok", OkHttpClient())
    }

    @After fun tearDown() { server.shutdown() }

    private fun json(body: String, session: String? = null) = MockResponse()
        .setHeader("Content-Type", "application/json")
        .apply { if (session != null) setHeader("Mcp-Session-Id", session) }
        .setBody(body)

    private fun sse(body: String, session: String? = null) = MockResponse()
        .setHeader("Content-Type", "text/event-stream")
        .apply { if (session != null) setHeader("Mcp-Session-Id", session) }
        .setBody(body)

    private fun initOk(session: String = "s1", id: Int = 0) = json(
        """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"alfred","version":"0.1.0"}}}""",
        session,
    )

    private fun accepted() = MockResponse().setResponseCode(202)

    private fun take(): RecordedRequest = server.takeRequest(5, TimeUnit.SECONDS)!!

    private fun method(r: RecordedRequest): String? =
        Json.parseToJsonElement(r.body.readUtf8()).jsonObject["method"]?.jsonPrimitive?.content

    @Test fun initializeThenListToolsSendsSessionHeader() = runBlocking {
        server.enqueue(initOk())
        server.enqueue(accepted())
        server.enqueue(json("""{"jsonrpc":"2.0","id":1,"result":{"tools":[{"name":"list_show","description":"Show a list","inputSchema":{"type":"object","properties":{"list":{"type":"string"}}}}]}}"""))

        val tools = client.listTools()

        assertEquals(1, tools.size)
        assertEquals("list_show", tools[0].name)
        assertEquals("Show a list", tools[0].description)
        assertEquals(JsonPrimitive("object"), tools[0].inputSchema["type"])

        val init = take()
        assertEquals("/mcp", init.path)
        assertEquals("initialize", method(init))
        assertEquals("Bearer tok", init.getHeader("Authorization"))
        assertEquals("application/json, text/event-stream", init.getHeader("Accept"))
        assertNull(init.getHeader("Mcp-Session-Id"))

        val note = take()
        assertEquals("notifications/initialized", method(note))
        assertEquals("s1", note.getHeader("Mcp-Session-Id"))

        val list = take()
        assertEquals("tools/list", method(list))
        assertEquals("s1", list.getHeader("Mcp-Session-Id"))
        assertEquals("Bearer tok", list.getHeader("Authorization"))
    }

    private suspend fun listWith(toolsJson: String): List<co.dbdigital.alfred.tools.ToolDefinition> {
        server.enqueue(initOk())
        server.enqueue(accepted())
        server.enqueue(json("""{"jsonrpc":"2.0","id":1,"result":{"tools":[$toolsJson]}}"""))
        return client.listTools()
    }

    @Test fun metaMarksConfirmation() = runBlocking {
        val t = listWith("""{"name":"do_it","description":"d","inputSchema":{"type":"object"},"_meta":{"alfred/requiresConfirmation":true}}""").single()
        assertTrue(t.requiresConfirmation)
        assertFalse(t.hidden)
    }

    @Test fun metaMarksHidden() = runBlocking {
        val t = listWith("""{"name":"preview_email","description":"d","inputSchema":{"type":"object"},"_meta":{"alfred/hidden":true}}""").single()
        assertTrue(t.hidden)
        assertFalse(t.requiresConfirmation)
    }

    @Test fun sendEmailWithoutMarkerStillConfirmed() = runBlocking {
        val tools = listWith(
            """{"name":"send_email","description":"d","inputSchema":{"type":"object"}},""" +
                """{"name":"reply_email","description":"d","inputSchema":{"type":"object"}},""" +
                """{"name":"read_email","description":"d","inputSchema":{"type":"object"}}""",
        )
        assertEquals(listOf(true, true, false), tools.map { it.requiresConfirmation })
    }

    @Test fun parsesSseResponse() = runBlocking {
        server.enqueue(sse("data: {\"jsonrpc\":\"2.0\",\"id\":0,\"result\":{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},\"serverInfo\":{\"name\":\"alfred\",\"version\":\"0.1.0\"}}}\n\n", "s1"))
        server.enqueue(accepted())
        server.enqueue(sse("id: 0\nevent: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/message\",\"params\":{}}\n\ndata: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"pong\"}],\"isError\":false}}\n\n"))

        val result = client.callTool("ping", JsonObject(emptyMap()))

        assertEquals(listOf("pong"), result.content)
        assertFalse(result.isError)
    }

    @Test fun toolsCallMapsTextAndIsError() = runBlocking {
        server.enqueue(initOk())
        server.enqueue(accepted())
        server.enqueue(json("""{"jsonrpc":"2.0","id":1,"result":{"content":[{"type":"text","text":"No list called Shopping."},{"type":"image","data":"x","mimeType":"image/png"},{"type":"text","text":"Lists: Groceries"}],"isError":true}}"""))

        val result = client.callTool("list_show", buildJsonObject { put("list", "Shopping") })

        assertEquals(listOf("No list called Shopping.", "Lists: Groceries"), result.content)
        assertTrue(result.isError)
        take(); take()
        val call = Json.parseToJsonElement(take().body.readUtf8()).jsonObject
        assertEquals("tools/call", call["method"]!!.jsonPrimitive.content)
        val params = call["params"]!!.jsonObject
        assertEquals("list_show", params["name"]!!.jsonPrimitive.content)
        assertEquals("Shopping", params["arguments"]!!.jsonObject["list"]!!.jsonPrimitive.content)
    }

    @Test fun unauthorizedThrowsMcpAuthException() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        try {
            client.listTools()
            fail("expected McpAuthException")
        } catch (e: McpAuthException) {
            // expected
        }
    }

    @Test fun jsonRpcErrorThrows() = runBlocking {
        server.enqueue(initOk())
        server.enqueue(accepted())
        server.enqueue(json("""{"jsonrpc":"2.0","id":1,"error":{"code":-32602,"message":"tool not found"}}"""))
        try {
            client.callTool("nope", JsonObject(emptyMap()))
            fail("expected McpException")
        } catch (e: McpException) {
            assertTrue(e.message!!.contains("tool not found"))
        }
    }

    @Test fun reinitialisesAfterSessionLost() = runBlocking {
        server.enqueue(initOk("s1"))
        server.enqueue(accepted())
        server.enqueue(json("""{"jsonrpc":"2.0","id":1,"result":{"tools":[]}}"""))
        server.enqueue(MockResponse().setResponseCode(404).setBody("Session not found"))
        // ids: initialize 0, tools/list 1, lost tools/call 2, re-initialize 3, retried tools/call 4.
        server.enqueue(initOk("s2", id = 3))
        server.enqueue(accepted())
        server.enqueue(json("""{"jsonrpc":"2.0","id":4,"result":{"content":[{"type":"text","text":"pong"}]}}"""))

        client.listTools()
        val result = client.callTool("ping", JsonObject(emptyMap()))

        assertEquals(listOf("pong"), result.content)
        take(); take(); take()
        val lost = take()
        assertEquals("tools/call", method(lost))
        assertEquals("s1", lost.getHeader("Mcp-Session-Id"))
        val reinit = take()
        assertEquals("initialize", method(reinit))
        assertNull(reinit.getHeader("Mcp-Session-Id"))
        assertEquals("notifications/initialized", method(take()))
        val retry = take()
        assertEquals("tools/call", method(retry))
        assertEquals("s2", retry.getHeader("Mcp-Session-Id"))
    }

    @Test fun sessionLostTwiceThrowsMcpException() = runBlocking {
        server.enqueue(initOk("s1"))
        server.enqueue(accepted())
        server.enqueue(MockResponse().setResponseCode(404).setBody("Session not found"))
        server.enqueue(initOk("s2", id = 2))
        server.enqueue(accepted())
        server.enqueue(MockResponse().setResponseCode(404).setBody("Session not found"))
        try {
            client.callTool("ping", JsonObject(emptyMap()))
            fail("expected McpException")
        } catch (e: McpException) {
            assertFalse(e is McpAuthException)
        }
    }

    @Test fun sessionLostDuringReinitialiseThrowsMcpException() = runBlocking {
        server.enqueue(initOk("s1"))
        server.enqueue(accepted())
        server.enqueue(MockResponse().setResponseCode(404).setBody("Session not found"))
        server.enqueue(initOk("s2", id = 2))
        server.enqueue(MockResponse().setResponseCode(400).setBody("Bad Request: session not found"))
        try {
            client.callTool("ping", JsonObject(emptyMap()))
            fail("expected McpException")
        } catch (e: McpException) {
            // expected
        }
    }

    @Test fun cancellationAbortsInFlightCall() = runBlocking {
        server.enqueue(initOk())
        server.enqueue(accepted())
        // The server reads the request and never answers.
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val started = System.nanoTime()
        try {
            withTimeout(200) { client.callTool("ping", JsonObject(emptyMap())) }
            fail("expected timeout")
        } catch (e: TimeoutCancellationException) {
            // expected
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("took ${elapsedMs}ms", elapsedMs < 2_000)
    }

    @Test fun cancellationAbortsSlowSseBody() = runBlocking {
        server.enqueue(initOk())
        server.enqueue(accepted())
        server.enqueue(
            sse("data: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[]}}\n\n")
                // Headers arrive at once, the body stalls (kept under MockWebServer's 5s shutdown wait).
                .setBodyDelay(3, TimeUnit.SECONDS),
        )
        val started = System.nanoTime()
        try {
            withTimeout(200) { client.callTool("ping", JsonObject(emptyMap())) }
            fail("expected timeout")
        } catch (e: TimeoutCancellationException) {
            // expected
        }
        assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000)
    }

    @Test fun ignoresServerRequestWithSameId() = runBlocking {
        server.enqueue(initOk())
        server.enqueue(accepted())
        server.enqueue(sse(
            "data: {\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"sampling/createMessage\",\"params\":{}}\n\n" +
                "data: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"pong\"}]}}\n\n",
        ))

        val result = client.callTool("ping", JsonObject(emptyMap()))

        assertEquals(listOf("pong"), result.content)
    }

    /** add_item's inputSchema exactly as the Rust server's tools/list emits it (schemars 2020-12). */
    private val addItemSchema = """{"${'$'}schema":"https://json-schema.org/draft/2020-12/schema","properties":{"due_date":{"default":null,"description":"Optional due date as an ISO date, YYYY-MM-DD.","type":["string","null"]},"list":{"description":"Which list, by name. Near matches are fine.","type":"string"},"notes":{"default":null,"description":"Optional extra notes.","type":["string","null"]},"text":{"description":"The item to add, e.g. \"milk\".","type":"string"}},"required":["list","text"],"type":"object"}"""

    @Test fun sanitisesServerToolSchema() = runBlocking {
        server.enqueue(initOk())
        server.enqueue(accepted())
        server.enqueue(json("""{"jsonrpc":"2.0","id":1,"result":{"tools":[{"name":"add_item","description":"Add an item","inputSchema":$addItemSchema}]}}"""))

        val schema = client.listTools().single().inputSchema

        val expected = Json.parseToJsonElement(
            """{"properties":{"due_date":{"description":"Optional due date as an ISO date, YYYY-MM-DD.","type":"string"},"list":{"description":"Which list, by name. Near matches are fine.","type":"string"},"notes":{"description":"Optional extra notes.","type":"string"},"text":{"description":"The item to add, e.g. \"milk\".","type":"string"}},"required":["list","text"],"type":"object"}""",
        )
        assertEquals(expected, schema)
    }

    @Test fun sanitiserCollapsesNullableBooleanAndKeepsOtherTypeArrays() {
        val raw = Json.parseToJsonElement(
            """{"type":"object","properties":{"include_done":{"default":null,"type":["boolean","null"]},"either":{"type":["string","integer"]},"nested":{"type":"object","properties":{"x":{"type":["null","string"],"default":"a"}}}}}""",
        ).jsonObject
        val expected = Json.parseToJsonElement(
            """{"type":"object","properties":{"include_done":{"type":"boolean"},"either":{"type":["string","integer"]},"nested":{"type":"object","properties":{"x":{"type":"string"}}}}}""",
        )
        assertEquals(expected, sanitiseToolSchema(raw))
    }
}
