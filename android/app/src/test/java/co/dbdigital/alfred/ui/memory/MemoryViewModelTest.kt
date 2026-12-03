package co.dbdigital.alfred.ui.memory

import android.app.Application
import co.dbdigital.alfred.lists.SyncResponse
import co.dbdigital.alfred.lists.SyncTestEnv
import co.dbdigital.alfred.lists.serverFact
import co.dbdigital.alfred.lists.serverPerson
import co.dbdigital.alfred.memory.MemoryRepository
import co.dbdigital.alfred.people.PeopleRepository
import co.dbdigital.alfred.ui.memory.humaniseKey as humanise
import co.dbdigital.alfred.ui.memory.updatedLabel as updatedText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MemoryViewModelTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var env: SyncTestEnv
    private lateinit var memory: MemoryRepository
    private lateinit var people: PeopleRepository

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        env = SyncTestEnv(tmp)
        memory = MemoryRepository(env.db.factsDao(), env.db.peopleDao(), env.engine, clock = { env.now })
        people = PeopleRepository(env.db.peopleDao(), env.engine, clock = { env.now })
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
        env.close()
    }

    private fun <T> await(block: suspend () -> T): T = runBlocking { withTimeout(5_000) { block() } }

    private fun seed() = await {
        env.syncWith(
            SyncResponse(
                5,
                people = listOf(serverPerson("P1", "Kate", 1)),
                facts = listOf(
                    serverFact("F1", "car_reg", "AB12 CDE", 2, source = "said"),
                    serverFact("F2", "kate_shoe_size", "6", 3, personId = "P1", source = "extracted"),
                    serverFact("F3", "coffee", "Flat white", 4, source = "extracted"),
                ),
            ),
        )
    }

    private fun vm() = MemoryViewModel(memory, people)

    @Test fun humaniseKey() {
        assertEquals("Car reg", humanise("car_reg"))
        assertEquals("Kate shoe size", humanise("kate_shoe_size"))
        assertEquals("Coffee", humanise("coffee"))
    }

    @Test fun updatedLabelFormats() {
        val zone = ZoneId.of("Europe/London")
        val at = ZonedDateTime.of(2026, 12, 3, 9, 0, 0, 0, zone).toInstant().toEpochMilli()
        val sameDay = ZonedDateTime.of(2026, 12, 3, 23, 0, 0, 0, zone).toInstant().toEpochMilli()
        val later = ZonedDateTime.of(2026, 12, 5, 9, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals("Updated today", updatedText(at, sameDay, zone))
        assertEquals("Updated 3 Dec", updatedText(at, later, zone))
    }

    @Test fun searchMatchesKeyAndValue() {
        seed()
        val vm = vm()
        assertEquals(3, await { vm.state.first { it.loaded } }.rows.size)

        vm.setQuery("SHOE")
        assertEquals(listOf("F2"), await { vm.state.first { it.rows.size == 1 } }.rows.map { it.fact.id })

        vm.setQuery("flat WHITE")
        assertEquals(listOf("F3"), await { vm.state.first { it.rows.size == 1 && it.rows[0].fact.id == "F3" } }.rows.map { it.fact.id })

        vm.setQuery("car reg")
        assertEquals(listOf("F1"), await { vm.state.first { it.rows.size == 1 && it.rows[0].fact.id == "F1" } }.rows.map { it.fact.id })
    }

    @Test fun extractedOnlyFilter() {
        seed()
        val vm = vm()
        vm.setExtractedOnly(true)
        val rows = await { vm.state.first { it.loaded && it.rows.size == 2 } }.rows
        assertTrue(rows.all { it.fact.source == "extracted" })
        assertEquals("Kate", rows.first { it.fact.id == "F2" }.personName)
    }

    @Test fun saveEditSetsSaidAndPinned() {
        seed()
        val vm = vm()
        vm.startEdit(await { memory.facts().first() }.first { it.id == "F3" })
        vm.saveEdit("  Espresso ", true)

        val fact = await { memory.facts().first() }.first { it.id == "F3" }
        assertEquals("Espresso", fact.value)
        assertEquals("said", fact.source)
        assertTrue(fact.pinned)
        assertEquals(null, vm.editing.value)
    }

    @Test fun deleteRemoves() {
        seed()
        val vm = vm()
        vm.delete(await { memory.facts().first() }.first { it.id == "F1" })

        assertEquals(setOf("F2", "F3"), await { memory.facts().first() }.map { it.id }.toSet())
        assertEquals("Forgotten Car reg.", vm.message.value)
    }
}
