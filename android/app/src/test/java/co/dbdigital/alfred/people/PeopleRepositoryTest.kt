package co.dbdigital.alfred.people

import android.app.Application
import co.dbdigital.alfred.lists.SyncResponse
import co.dbdigital.alfred.lists.SyncResult
import co.dbdigital.alfred.lists.SyncTestEnv
import co.dbdigital.alfred.lists.serverFact
import co.dbdigital.alfred.lists.serverGift
import co.dbdigital.alfred.lists.serverPerson
import co.dbdigital.alfred.memory.ExtractOutcome
import co.dbdigital.alfred.memory.MemoryRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
class PeopleRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var env: SyncTestEnv
    private lateinit var people: PeopleRepository
    private lateinit var memory: MemoryRepository
    private val dao get() = env.db.peopleDao()
    private val facts get() = env.db.factsDao()

    @Before fun setUp() {
        env = SyncTestEnv(tmp)
        people = PeopleRepository(env.db.peopleDao(), env.engine, clock = { env.now })
        memory = MemoryRepository(env.db.factsDao(), env.db.peopleDao(), env.engine, clock = { env.now })
    }

    @After fun tearDown() = env.close()

    private fun serverItemFor(id: String, rev: Long) =
        co.dbdigital.alfred.lists.SyncItem(id, "L1", "milk", false, null, null, 1.0, rev, 10, 10 + rev, null)

    /** Kate (P1) with a gift idea (G1) and a fact linked to her (F1), all clean. */
    private suspend fun seedKate() {
        env.syncWith(
            SyncResponse(
                rev = 4,
                people = listOf(serverPerson("P1", "Kate", 2, relationship = "sister")),
                giftIdeas = listOf(serverGift("G1", "P1", "scarf", 3)),
                facts = listOf(serverFact("F1", "kate_shoe_size", "6", 4, personId = "P1")),
            ),
        )
    }

    @Test fun pushBatchIncludesDirtyPeopleFactsGifts() = runBlocking {
        val added = people.addPerson("  Kate ", "sister", Birthday(3, 14))
        assertTrue(added is AddResult.Added)
        val kate = (added as AddResult.Added).person
        people.addGiftIdea(kate.id, " scarf ")
        assertEquals(ExtractOutcome.Created, memory.upsertExtracted("Car Reg", "AB12 CDE", null))
        assertTrue(env.enqueued >= 3)

        env.api.handler = { c ->
            SyncResponse(
                rev = 5,
                people = c.batch.people.map { it.copy(rev = 5) },
                giftIdeas = c.batch.giftIdeas.map { it.copy(rev = 5) },
                facts = c.batch.facts.map { it.copy(rev = 5) },
            )
        }
        assertEquals(SyncResult.Ok, env.engine.sync())

        val batch = env.api.calls.first().batch
        val person = batch.people.single()
        assertEquals(kate.id, person.id)
        assertEquals("Kate", person.name)
        assertEquals("sister", person.relationship)
        assertEquals(3, person.birthdayMonth)
        assertEquals(14, person.birthdayDay)
        assertNull(person.birthdayYear)
        val gift = batch.giftIdeas.single()
        assertEquals(kate.id, gift.personId)
        assertEquals("scarf", gift.idea)
        val fact = batch.facts.single()
        assertEquals("car_reg", fact.key)
        assertEquals("AB12 CDE", fact.value)
        assertEquals("extracted", fact.source)
        assertTrue(batch.items.isEmpty())

        assertFalse(dao.personRow(kate.id)!!.dirty)
        assertFalse(dao.giftRow(gift.id)!!.dirty)
        assertFalse(facts.factRow(fact.id)!!.dirty)
        assertEquals(5L, dao.personRow(kate.id)!!.rev)

        env.engine.sync()
        val next = env.api.calls.last().batch
        assertTrue(next.people.isEmpty() && next.giftIdeas.isEmpty() && next.facts.isEmpty())
    }

    @Test fun serverTombstoneWinsForPerson() = runBlocking {
        seedKate()
        people.updatePerson("P1", "Kate", "sister", null, notes = "likes tea")

        // The person was deleted on the server; she is edited again mid-push so the row is
        // still dirty when the tombstone arrives. The server's cascade rows are left out so
        // the local cascade is what's tested.
        var first = true
        env.api.handler = {
            if (first) {
                first = false
                people.updatePerson("P1", "Kate", "sister", null, notes = "likes coffee")
                SyncResponse(5, people = listOf(serverPerson("P1", "Kate", 5, deletedAt = 99)))
            } else {
                SyncResponse(5)
            }
        }
        assertEquals(SyncResult.Ok, env.engine.sync())

        assertTrue(people.people().first().isEmpty())
        assertNull(people.person("P1").first())
        val row = dao.personRow("P1")!!
        assertEquals(99L, row.deletedAt)
        assertFalse(row.dirty)
        assertTrue(people.giftIdeas("P1").first().isEmpty())
        val gift = dao.giftRow("G1")!!
        assertNotNull(gift.deletedAt)
        assertFalse(gift.dirty)
        val fact = facts.factRow("F1")!!
        assertNull(fact.personId)
        assertFalse(fact.dirty)
    }

    @Test fun mergedPersonTombstoneRepointsGiftsAndFacts() = runBlocking {
        seedKate()

        // The server merged P1 into P2. The tombstone arrives before the canonical row, and a
        // gift idea for P1 is added mid-push, so it is dirty when the merge is applied.
        var first = true
        var midPush = ""
        env.api.handler = { c ->
            if (first) {
                first = false
                people.addGiftIdea("P1", "book")
                midPush = dao.liveGiftIdeasNow("P1").single { it.idea == "book" }.id
                SyncResponse(
                    6,
                    people = listOf(
                        serverPerson("P1", "Kate", 5, deletedAt = 99, mergedInto = "P2"),
                        serverPerson("P2", "Kate", 6, relationship = "sister"),
                    ),
                )
            } else {
                SyncResponse(7, giftIdeas = c.batch.giftIdeas.map { it.copy(rev = 7) })
            }
        }
        assertEquals(SyncResult.Ok, env.engine.sync())

        assertEquals(listOf("P2"), people.people().first().map { it.id })
        assertEquals(setOf("scarf", "book"), people.giftIdeas("P2").first().map { it.idea }.toSet())
        assertFalse(dao.giftRow("G1")!!.dirty)
        assertEquals("P2", facts.factRow("F1")!!.personId)
        assertFalse(facts.factRow("F1")!!.dirty)
        // The mid-push gift idea stayed dirty and was pushed again, now pointing at P2.
        val repushed = env.api.calls[2].batch.giftIdeas.single()
        assertEquals(midPush, repushed.id)
        assertEquals("P2", repushed.personId)
        assertFalse(dao.giftRow(midPush)!!.dirty)
    }

    @Test fun pushedPersonMergedAwayIsConfirmed() = runBlocking {
        seedKate()
        val added = people.addPerson("Tom", null, null) as AddResult.Added

        // The server merged the pushed Tom into its own T2 and returns only the canonical row
        // and the tombstone: the pushed row is still confirmed.
        env.api.handler = {
            SyncResponse(
                8,
                people = listOf(
                    serverPerson("T2", "Tom", 7),
                    serverPerson(added.person.id, "Tom", 8, deletedAt = 99, mergedInto = "T2"),
                ),
            )
        }
        assertEquals(SyncResult.Ok, env.engine.sync())

        assertEquals(listOf("Kate", "Tom"), people.people().first().map { it.name })
        assertEquals("T2", people.people().first().last().id)
        assertFalse(dao.personRow(added.person.id)!!.dirty)
        assertEquals(1, env.api.calls.size - 1) // one push after the seed
    }

    @Test fun addPersonRefusesExistingName() = runBlocking {
        env.syncWith(
            SyncResponse(
                3,
                people = listOf(serverPerson("P1", "Kate O'Brien", 2), serverPerson("P9", "Tom", 3, deletedAt = 50)),
            ),
        )
        env.enqueued = 0

        val clash = people.addPerson("  kate   obrien ", null, null)
        assertTrue(clash is AddResult.AlreadyExists)
        assertEquals("P1", (clash as AddResult.AlreadyExists).person.id)
        assertTrue(people.addPerson("KATE O'BRIEN!", null, null) is AddResult.AlreadyExists)
        assertEquals(0, env.enqueued)

        // A deleted person's name is free again.
        assertTrue(people.addPerson("tom", null, null) is AddResult.Added)
        assertEquals(listOf("Kate O'Brien", "tom"), people.people().first().map { it.name })
        assertEquals(1, env.enqueued)
    }

    @Test fun updatePersonRefusesRenameOntoAnotherPerson() = runBlocking {
        env.syncWith(SyncResponse(3, people = listOf(serverPerson("P1", "Kate", 2), serverPerson("P2", "Tom", 3))))

        assertEquals(UpdateResult.NameTaken, people.updatePerson("P2", "kate", null, null))
        assertEquals(UpdateResult.Updated, people.updatePerson("P1", "KATE", "sister", Birthday(2, 29)))
        val kate = people.person("P1").first()!!
        assertEquals("KATE", kate.name)
        assertEquals(2, kate.birthdayMonth)
        assertTrue(kate.dirty)
        assertFalse(dao.personRow("P2")!!.dirty)
        assertEquals(UpdateResult.NotFound, people.updatePerson("nope", "X", null, null))
    }

    @Test fun deletePersonCascadesLocally() = runBlocking {
        seedKate()
        people.addGiftIdea("P1", "book")
        env.syncWith(SyncResponse(4))
        env.now = 5_000

        people.deletePerson("P1")

        assertTrue(people.people().first().isEmpty())
        assertTrue(people.giftIdeas("P1").first().isEmpty())
        val fact = memory.facts().first().single()
        assertNull(fact.personId)
        assertTrue(fact.dirty)

        env.api.handler = { SyncResponse(4) }
        env.engine.sync()
        val batch = env.api.calls.last().batch
        assertEquals(5_000L, batch.people.single().deletedAt)
        assertEquals(2, batch.giftIdeas.size)
        assertTrue(batch.giftIdeas.all { it.deletedAt == 5_000L })
        assertEquals("F1", batch.facts.single().id)
        assertNull(batch.facts.single().personId)
        assertNull(batch.facts.single().deletedAt)
    }

    @Test fun giftIdeaEditsAreDirty() = runBlocking {
        seedKate()

        people.setBought("G1", true)
        assertTrue(people.giftIdeas("P1").first().single().bought)
        assertTrue(dao.giftRow("G1")!!.dirty)
        people.deleteGiftIdea("G1")
        assertTrue(people.giftIdeas("P1").first().isEmpty())

        env.api.handler = { SyncResponse(4) }
        env.engine.sync()
        val pushed = env.api.calls.last().batch.giftIdeas.single()
        assertTrue(pushed.bought)
        assertNotNull(pushed.deletedAt)
    }

    @Test fun m2ShapedResponseKeepsNewEntitiesDirty() = runBlocking {
        env.syncWith(SyncResponse(2, lists = emptyList(), items = listOf(serverItemFor("I1", 2))))
        val kate = (people.addPerson("Kate", null, null) as AddResult.Added).person
        memory.upsertExtracted("car_reg", "AB12 CDE", null)
        env.db.listsDao().setDone("I1", true, 5)

        // An M2 server ignores the unknown collections, returns 2xx and has no people/facts keys.
        env.api.m2Server = true
        env.api.handler = { c -> SyncResponse(3, items = c.items.map { it.copy(rev = 3) }) }
        assertEquals(SyncResult.Ok, env.engine.sync())

        assertEquals(1, env.api.calls.size - 1) // no extra rounds against an M2 server
        assertTrue(dao.personRow(kate.id)!!.dirty)
        assertTrue(memory.facts().first().single().dirty)
        assertFalse(env.db.listsDao().item("I1")!!.dirty)
    }

    @Test fun updatePersonWithoutNicknamesKeepsThem() = runBlocking {
        env.syncWith(
            SyncResponse(
                2,
                people = listOf(
                    serverPerson("P1", "Kate", 2, relationship = "sister")
                        .copy(nicknames = listOf("Katie"), notes = "likes tea", birthdayMonth = 3, birthdayDay = 14),
                ),
            ),
        )

        // Omitted (null) fields are kept.
        assertEquals(UpdateResult.Updated, people.updatePerson("P1", relationship = "big sister"))
        var kate = people.person("P1").first()!!
        assertEquals("Kate", kate.name)
        assertEquals("big sister", kate.relationship)
        assertEquals(listOf("Katie"), kate.nicknames)
        assertEquals("likes tea", kate.notes)
        assertEquals(3, kate.birthdayMonth)

        // Empty values clear.
        people.updatePerson("P1", nicknames = emptyList(), notes = "", relationship = " ", clearBirthday = true)
        kate = people.person("P1").first()!!
        assertTrue(kate.nicknames.isEmpty())
        assertNull(kate.notes)
        assertNull(kate.relationship)
        assertNull(kate.birthdayMonth)
        assertNull(kate.birthdayDay)
    }

    @Test fun personKeyMatchesServer() {
        assertEquals("kate obrien", personKey("  Kate O'Brien! "))
        assertEquals("maryjane", personKey("Mary-Jane"))
        assertEquals("my list", personKey("My  List"))
    }
}
