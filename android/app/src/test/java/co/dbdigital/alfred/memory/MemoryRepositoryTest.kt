package co.dbdigital.alfred.memory

import android.app.Application
import co.dbdigital.alfred.lists.SyncResponse
import co.dbdigital.alfred.lists.SyncTestEnv
import co.dbdigital.alfred.lists.serverFact
import co.dbdigital.alfred.lists.serverPerson
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MemoryRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var env: SyncTestEnv
    private lateinit var memory: MemoryRepository
    private val dao get() = env.db.factsDao()

    @Before fun setUp() {
        env = SyncTestEnv(tmp)
        memory = MemoryRepository(env.db.factsDao(), env.db.peopleDao(), env.engine, clock = { env.now })
    }

    @After fun tearDown() = env.close()

    @Test fun editFactSetsSaid() = runBlocking {
        env.syncWith(SyncResponse(3, facts = listOf(serverFact("F1", "car_reg", "AB12 CDE", 3, source = "extracted"))))
        env.enqueued = 0
        env.now = 7_000

        memory.editFact("F1", "  XY34 ZZZ ", pinned = true)

        val fact = memory.facts().first().single()
        assertEquals("XY34 ZZZ", fact.value)
        assertEquals("said", fact.source)
        assertTrue(fact.pinned)
        assertTrue(fact.dirty)
        assertEquals(7_000L, fact.updatedAt)
        assertEquals(1, env.enqueued)

        env.api.handler = { SyncResponse(3) }
        env.engine.sync()
        val pushed = env.api.calls.last().batch.facts.single()
        assertEquals("said", pushed.source)
        assertTrue(pushed.pinned)
    }

    @Test fun deleteFactHidesItAndPushesTombstone() = runBlocking {
        env.syncWith(SyncResponse(3, facts = listOf(serverFact("F1", "car_reg", "AB12 CDE", 3))))
        env.now = 8_000

        memory.deleteFact("F1")

        assertTrue(memory.facts().first().isEmpty())
        env.api.handler = { SyncResponse(3) }
        env.engine.sync()
        assertEquals(8_000L, env.api.calls.last().batch.facts.single().deletedAt)
    }

    @Test fun upsertExtractedUpdatesExistingKeyKeepsPinned() = runBlocking {
        env.syncWith(SyncResponse(3, facts = listOf(serverFact("F1", "car_reg", "AB12 CDE", 3, pinned = true))))

        assertEquals(ExtractOutcome.Updated, memory.upsertExtracted("Car Reg", "XY34 ZZZ", null))

        val fact = memory.facts().first().single()
        assertEquals("F1", fact.id)
        assertEquals("car_reg", fact.key)
        assertEquals("XY34 ZZZ", fact.value)
        assertEquals("extracted", fact.source)
        assertTrue(fact.pinned)
        assertTrue(fact.dirty)
    }

    @Test fun upsertExtractedSameValueUnchanged() = runBlocking {
        env.syncWith(SyncResponse(3, facts = listOf(serverFact("F1", "car_reg", "AB12 CDE", 3))))
        env.enqueued = 0
        env.now = 9_000

        assertEquals(ExtractOutcome.Unchanged, memory.upsertExtracted("car reg", " AB12 CDE ", null))

        val fact = dao.factRow("F1")!!
        assertFalse(fact.dirty)
        assertEquals("said", fact.source)
        assertEquals(13L, fact.updatedAt)
        assertEquals(0, env.enqueued)
    }

    @Test fun upsertExtractedLinksPersonOnlyWhenGiven() = runBlocking {
        env.syncWith(
            SyncResponse(
                3,
                people = listOf(serverPerson("P1", "Kate", 1)),
                facts = listOf(serverFact("F1", "kate_shoe_size", "5", 3, personId = "P1")),
            ),
        )

        memory.upsertExtracted("Kate's shoe size", "6", null)
        assertEquals("P1", dao.factRow("F1")!!.personId)
        assertEquals(ExtractOutcome.Created, memory.upsertExtracted("Kate's coat size", "12", "P1"))
        assertEquals("P1", memory.facts().first().single { it.key == "kate_coat_size" }.personId)
    }

    @Test fun upsertExtractedNeverResurrectsATombstone() = runBlocking {
        env.syncWith(SyncResponse(3, facts = listOf(serverFact("F1", "car_reg", "AB12 CDE", 3, deletedAt = 50))))

        assertEquals(ExtractOutcome.Created, memory.upsertExtracted("car_reg", "AB12 CDE", null))

        val fact = memory.facts().first().single()
        assertNotEquals("F1", fact.id)
        assertEquals(7, java.util.UUID.fromString(fact.id).version())
        assertFalse(fact.pinned)
        assertEquals("extracted", fact.source)
        assertEquals(50L, dao.factRow("F1")!!.deletedAt)
    }

    @Test fun mergedFactTombstoneDropsTheLocalDuplicate() = runBlocking {
        assertEquals(ExtractOutcome.Created, memory.upsertExtracted("car_reg", "XY34 ZZZ", null))
        val local = memory.facts().first().single().id

        // The server already had car_reg: it merged the pushed row into F2.
        env.api.handler = {
            SyncResponse(
                5,
                facts = listOf(
                    serverFact("F2", "car_reg", "XY34 ZZZ", 4, source = "extracted", pinned = true),
                    serverFact(local, "car_reg", "XY34 ZZZ", 5, deletedAt = 99, mergedInto = "F2"),
                ),
            )
        }
        env.engine.sync()

        assertEquals(listOf("F2"), memory.facts().first().map { it.id })
        assertFalse(dao.factRow(local)!!.dirty)
    }

    @Test fun factsAreNewestFirstAndSnapshotHasLiveRows() = runBlocking {
        env.syncWith(
            SyncResponse(
                4,
                people = listOf(serverPerson("P1", "Kate", 1), serverPerson("P2", "Gone", 2, deletedAt = 5)),
                facts = listOf(serverFact("F1", "a", "1", 3), serverFact("F2", "b", "2", 4), serverFact("F3", "c", "3", 2, deletedAt = 9)),
            ),
        )

        assertEquals(listOf("F2", "F1"), memory.facts().first().map { it.id })
        val (facts, people) = memory.snapshot()
        assertEquals(setOf("F1", "F2"), facts.map { it.id }.toSet())
        assertEquals(listOf("P1"), people.map { it.id })
    }

    @Test fun normaliseKeyMatchesServer() {
        assertEquals("car_reg", normaliseKey("Car Reg!"))
        assertEquals("wifi_password_home", normaliseKey("  wifi-password / home "))
        assertEquals("a_b", normaliseKey("__a__b__"))
        assertEquals("car_reg", normaliseKey("car_reg"))
        assertEquals("", normaliseKey("!!!"))
        assertEquals("kate_shoe_size", normaliseKey("Kate's shoe size"))
        assertEquals("kate_shoe_size", normaliseKey("Kate\u2019s Shoe Size"))
        assertEquals("dont", normaliseKey("don't"))
        assertEquals("james_car", normaliseKey("James's car"))
        assertEquals("o_list", normaliseKey("O's-list"))
        assertEquals("itsy", normaliseKey("it'sy"))
    }
}
