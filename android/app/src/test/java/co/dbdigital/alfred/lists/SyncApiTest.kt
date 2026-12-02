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

        val r = api.push(base, "tok", PushBatch(since = 5, items = listOf(pushed)))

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

    @Test fun syncApiParsesNewEntities() = runBlocking {
        server.enqueue(
            MockResponse().setHeader("Content-Type", "application/json").setBody(
                """
                {"rev":12,"lists":[],"items":[],
                 "people":[
                   {"id":"P1","name":"Kate","nicknames":["Katie"],"relationship":"sister",
                    "birthday_month":3,"birthday_day":14,"birthday_year":1990,"notes":null,
                    "rev":10,"created_at":100,"updated_at":200,"deleted_at":null,"merged_into":null},
                   {"id":"P0","name":"kate","nicknames":[],"relationship":null,"birthday_month":null,
                    "birthday_day":null,"birthday_year":null,"notes":null,"rev":11,"created_at":1,
                    "updated_at":2,"deleted_at":300,"merged_into":"P1"}
                 ],
                 "gift_ideas":[{"id":"G1","person_id":"P1","idea":"scarf","notes":"blue","bought":true,
                    "rev":11,"created_at":110,"updated_at":210,"deleted_at":null}],
                 "facts":[{"id":"F1","key":"car_reg","value":"AB12 CDE","person_id":null,"source":"extracted",
                    "pinned":true,"rev":12,"created_at":120,"updated_at":220,"deleted_at":null,"merged_into":null}]}
                """.trimIndent(),
            ),
        )
        val batch = PushBatch(
            since = 9,
            people = listOf(SyncPerson(id = "P9", name = "Tom", birthdayMonth = 1, birthdayDay = 2)),
            giftIdeas = listOf(SyncGiftIdea(id = "G9", personId = "P9", idea = "book")),
            facts = listOf(SyncFact(id = "F9", key = "wifi", value = "hunter2", source = "said", deletedAt = 5)),
        )

        val r = api.push(base, "tok", batch)

        assertEquals(12L, r.rev)
        assertEquals(
            SyncPerson("P1", "Kate", listOf("Katie"), "sister", 3, 14, 1990, null, 10, 100, 200, null, null),
            r.people!![0],
        )
        assertEquals("P1", r.people!![1].mergedInto)
        assertEquals(300L, r.people!![1].deletedAt)
        assertEquals(SyncGiftIdea("G1", "P1", "scarf", "blue", true, 11, 110, 210, null), r.giftIdeas!!.single())
        assertEquals(SyncFact("F1", "car_reg", "AB12 CDE", null, "extracted", true, 12, 120, 220, null, null), r.facts!!.single())

        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(9L, body["since"]!!.jsonPrimitive.long)
        assertTrue(body["items"]!!.jsonArray.isEmpty())
        val person = body["people"]!!.jsonArray.single().jsonObject
        assertEquals("Tom", person["name"]!!.jsonPrimitive.content)
        assertEquals(1L, person["birthday_month"]!!.jsonPrimitive.long)
        assertEquals(2L, person["birthday_day"]!!.jsonPrimitive.long)
        assertTrue(person["nicknames"]!!.jsonArray.isEmpty())
        val gift = body["gift_ideas"]!!.jsonArray.single().jsonObject
        assertEquals("P9", gift["person_id"]!!.jsonPrimitive.content)
        assertEquals(false, gift["bought"]!!.jsonPrimitive.boolean)
        val fact = body["facts"]!!.jsonArray.single().jsonObject
        assertEquals("wifi", fact["key"]!!.jsonPrimitive.content)
        assertEquals("said", fact["source"]!!.jsonPrimitive.content)
        assertEquals(5L, fact["deleted_at"]!!.jsonPrimitive.long)
        assertTrue("person_id" in fact)
    }

    @Test fun parsesRemindersAndToleratesMissingField() = runBlocking {
        server.enqueue(
            MockResponse().setHeader("Content-Type", "application/json").setBody(
                """
                {"rev":20,"lists":[],"items":[],"people":[],"gift_ideas":[],"facts":[],
                 "reminders":[{"id":"R1","text":"call mum","anchor_local":"2026-12-25T09:00",
                    "due_local":"2026-12-25T09:00","due_at":1798189200000,"repeat":"weekly","person_id":"P1",
                    "snoozed_until":1798192800000,"done_at":null,"rev":20,"created_at":100,"updated_at":200,
                    "deleted_at":null}]}
                """.trimIndent(),
            ),
        )
        val pushed = SyncReminder(
            id = "R9", text = "bins", anchorLocal = "2026-12-03T08:00", dueLocal = "2026-12-03T08:00",
            dueAt = 1, repeat = "none", doneAt = 5,
        )

        val r = api.push(base, "tok", PushBatch(since = 3, reminders = listOf(pushed)))

        assertEquals(
            SyncReminder(
                "R1", "call mum", "2026-12-25T09:00", "2026-12-25T09:00", 1798189200000, "weekly", "P1",
                1798192800000, null, 20, 100, 200, null,
            ),
            r.reminders!!.single(),
        )
        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val rem = body["reminders"]!!.jsonArray.single().jsonObject
        assertEquals("2026-12-03T08:00", rem["due_local"]!!.jsonPrimitive.content)
        assertEquals("2026-12-03T08:00", rem["anchor_local"]!!.jsonPrimitive.content)
        assertEquals("none", rem["repeat"]!!.jsonPrimitive.content)
        assertEquals(5L, rem["done_at"]!!.jsonPrimitive.long)
        assertTrue("snoozed_until" in rem && "person_id" in rem && "deleted_at" in rem)

        // An old server omits the field: null, so the engine keeps reminders dirty.
        server.enqueue(MockResponse().setBody(responseBody))
        assertNull(api.push(base, "tok", PushBatch(0)).reminders)
    }

    @Test fun m2ResponseHasNoNewCollections() = runBlocking {
        server.enqueue(MockResponse().setBody(responseBody))

        val r = api.push(base, "tok", PushBatch(0))

        // Absent collections stay null so the engine knows the server is M2.
        assertTrue(r.people == null && r.giftIdeas == null && r.facts == null)
    }

    @Test fun unauthorisedThrowsAuthException() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        try {
            api.push(base, "bad", PushBatch(0))
            fail("expected SyncAuthException")
        } catch (e: SyncAuthException) {
            // expected
        }
    }

    @Test fun badRequestThrowsRejected() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("item text must not be blank"))
        try {
            api.push(base, "tok", PushBatch(0))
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
                api.push(base, "tok", PushBatch(0))
                fail("expected IOException")
            } catch (e: IOException) {
                // expected
            }
        }
    }
}
