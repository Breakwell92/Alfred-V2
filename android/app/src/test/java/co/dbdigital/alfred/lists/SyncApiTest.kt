package co.dbdigital.alfred.lists

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException

class SyncApiTest {
    private lateinit var server: MockWebServer
    private lateinit var api: HttpSyncApi
    private val base get() = server.url("/").toString().trimEnd('/')

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        api = HttpSyncApi(OkHttpClient())
    }

    @After fun tearDown() { server.shutdown() }

    private val responseBody = """
        {"rev":7,
         "lists":[{"id":"L1","name":"Shopping","rev":3,"created_at":100,"updated_at":200,"deleted_at":null}],
         "items":[
           {"id":"I1","list_id":"L1","text":"milk","done":true,"due_date":"2026-12-03","notes":"semi",
            "position":2.5,"rev":7,"created_at":110,"updated_at":210,"deleted_at":null},
           {"id":"I2","list_id":"L1","text":"eggs","done":false,"due_date":null,"notes":null,
            "position":3.0,"rev":6,"created_at":120,"updated_at":220,"deleted_at":230}
         ]}
    """.trimIndent()

    @Test fun syncApiParsesSnakeCase() = runBlocking {
        server.enqueue(MockResponse().setBody(responseBody).setHeader("Content-Type", "application/json"))
        val pushed = SyncItem(
            id = "I9", listId = "L1", text = "bread", done = false, dueDate = null, notes = null,
            position = 4.0, rev = 0, createdAt = 1, updatedAt = 2, deletedAt = null,
        )

        val r = api.push(base, "tok", since = 5, items = listOf(pushed))

        assertEquals(7L, r.rev)
        assertEquals(SyncList("L1", "Shopping", 3, 100, 200, null), r.lists.single())
        assertEquals(
            SyncItem("I1", "L1", "milk", true, "2026-12-03", "semi", 2.5, 7, 110, 210, null),
            r.items[0],
        )
        assertEquals(230L, r.items[1].deletedAt)
        assertNull(r.items[1].dueDate)

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/api/sync", req.path)
        assertEquals("Bearer tok", req.getHeader("Authorization"))
        val body = Json.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals(5L, body["since"]!!.jsonPrimitive.long)
        val item = body["items"]!!.jsonArray.single().jsonObject
        assertEquals("I9", item["id"]!!.jsonPrimitive.content)
        assertEquals("L1", item["list_id"]!!.jsonPrimitive.content)
        assertEquals(false, item["done"]!!.jsonPrimitive.boolean)
        assertEquals(4.0, item["position"]!!.jsonPrimitive.double, 0.0)
        assertTrue("deleted_at" in item)
    }

    @Test fun unauthorisedThrowsAuthException() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        try {
            api.push(base, "bad", 0, emptyList())
            fail("expected SyncAuthException")
        } catch (e: SyncAuthException) {
            // expected
        }
    }

    @Test fun badRequestThrowsRejected() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("item text must not be blank"))
        try {
            api.push(base, "tok", 0, emptyList())
            fail("expected SyncRejectedException")
        } catch (e: SyncRejectedException) {
            assertTrue(e.message!!.contains("blank"))
        }
    }

    @Test fun serverErrorAndDisconnectAreIoExceptions() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        repeat(2) {
            try {
                api.push(base, "tok", 0, emptyList())
                fail("expected IOException")
            } catch (e: IOException) {
                // expected
            }
        }
    }
}
