package co.dbdigital.alfred.ui.people

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import co.dbdigital.alfred.lists.SyncTestEnv
import co.dbdigital.alfred.memory.MemoryRepository
import co.dbdigital.alfred.people.PeopleRepository
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PeopleViewModelTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var env: SyncTestEnv
    private lateinit var repo: PeopleRepository
    private lateinit var memory: MemoryRepository

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        env = SyncTestEnv(tmp)
        repo = PeopleRepository(env.db.peopleDao(), env.engine, clock = { env.now })
        memory = MemoryRepository(env.db.factsDao(), env.db.peopleDao(), env.engine, clock = { env.now })
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
        env.close()
    }

    private fun <T> await(block: suspend () -> T): T = runBlocking { withTimeout(5_000) { block() } }

    @Test fun addDuplicateShowsMessage() {
        await { repo.addPerson("Kate", null, null) }
        val vm = PeopleViewModel(repo)
        var added = false

        vm.addPerson("  kate ", null, null, null, "") { added = true }

        assertEquals("You already have Kate.", await { vm.message.first { it != null } })
        assertEquals(false, added)
        assertEquals(1, await { vm.state.first { it.loaded } }.people.size)
    }

    @Test fun addNewPersonCallsBackAndLists() {
        val vm = PeopleViewModel(repo)
        val added = CompletableDeferred<Unit>()

        vm.addPerson("Kate", "sister", 3, 14, "") { added.complete(Unit) }

        await { added.await() }
        val people = await { vm.state.first { it.people.isNotEmpty() } }.people
        assertEquals("Kate", people.single().name)
        assertNull(vm.message.value)
    }

    @Test fun birthdayFormatting() {
        assertEquals("14 Mar", formatBirthday(3, 14, null))
        assertEquals("14 Mar 1990", formatBirthday(3, 14, 1990))
        assertEquals("29 Feb", formatBirthday(2, 29, null))
        assertNull(formatBirthday(null, 14, null))
        assertNull(formatBirthday(3, null, 1990))
    }

    @Test fun deleteRequiresConfirmation() {
        val kate = (await { repo.addPerson("Kate", null, null) } as co.dbdigital.alfred.people.AddResult.Added).person
        val vm = PeopleViewModel(repo)

        vm.requestDelete(kate)

        assertEquals("Delete Kate and their gift ideas?", deleteQuestion(vm.pendingDelete.value!!.name))
        assertEquals(1, await { repo.people().first() }.size)

        vm.cancelDelete()
        assertNull(vm.pendingDelete.value)
        assertEquals(1, await { repo.people().first() }.size)

        vm.requestDelete(kate)
        vm.confirmDelete()
        assertNull(vm.pendingDelete.value)
        await { repo.people().first { it.isEmpty() } }
    }

    @Test fun nicknamesParsedFromCommaList() {
        assertEquals(listOf("Katie", "KB"), parseNicknames(" Katie, KB ,, "))
        assertEquals(emptyList<String>(), parseNicknames(" , "))
        assertEquals("Katie, KB", nicknamesText(listOf("Katie", "KB")))
    }

    @Test fun detailSaveKeepsBirthdayRulesAndReportsNameClash() {
        await { repo.addPerson("Kate", null, null) }
        val ann = (await { repo.addPerson("Ann", null, null) } as co.dbdigital.alfred.people.AddResult.Added).person
        val vm = PersonDetailViewModel(SavedStateHandle(mapOf("id" to ann.id)), repo, memory)
        val base = PersonEdit.from(await { vm.state.first { it.person != null } }.person!!)

        vm.save(base.copy(name = "Kate"))
        assertEquals("You already have Kate.", await { vm.message.first { it != null } })

        vm.clearMessage()
        vm.save(base.copy(name = "Annie", month = 3, day = 14, year = "1990", nicknames = "An, Nan"))
        val saved = await { vm.state.first { it.person?.name == "Annie" } }.person!!
        assertEquals(Triple(3, 14, 1990), Triple(saved.birthdayMonth, saved.birthdayDay, saved.birthdayYear))
        assertEquals(listOf("An", "Nan"), saved.nicknames)

        vm.save(PersonEdit.from(saved).copy(month = null, day = null))
        val cleared = await { vm.state.first { it.person?.birthdayMonth == null && it.person?.name == "Annie" } }.person!!
        assertNull(cleared.birthdayDay)
        assertNull(cleared.birthdayYear)
    }

    @Test fun boughtGiftIdeasListAfterUnbought() {
        val kate = (await { repo.addPerson("Kate", null, null) } as co.dbdigital.alfred.people.AddResult.Added).person
        val vm = PersonDetailViewModel(SavedStateHandle(mapOf("id" to kate.id)), repo, memory)

        vm.addGiftIdea("scarf")
        vm.addGiftIdea("book")
        val scarf = await { vm.state.first { it.gifts.size == 2 } }.gifts.first { it.idea == "scarf" }
        vm.setBought(scarf.id, true)

        val gifts = await { vm.state.first { s -> s.gifts.any { it.bought } } }.gifts
        assertEquals(listOf("book", "scarf"), gifts.map { it.idea })
    }

    @Test fun addWithImpossibleDateShowsMessageAndKeepsSheet() {
        val vm = PeopleViewModel(repo)
        var added = false

        vm.addPerson("Kate", null, 2, 30, "") { added = true }

        assertEquals("That isn't a real date.", vm.birthdayMessage.value)
        assertEquals(false, added)
        assertEquals(0, await { repo.people().first() }.size)

        vm.clearBirthdayMessage()
        assertNull(vm.birthdayMessage.value)
        vm.addPerson("Kate", null, 3, null, "") { added = true }
        assertEquals("That isn't a real date.", vm.birthdayMessage.value)
    }

    @Test fun saveWithBadYearShowsMessage() {
        val kate = (await { repo.addPerson("Kate", null, null) } as co.dbdigital.alfred.people.AddResult.Added).person
        val vm = PersonDetailViewModel(SavedStateHandle(mapOf("id" to kate.id)), repo, memory)
        val base = await { vm.baseline.first { it != null } }!!

        vm.save(base.copy(month = 3, day = 14, year = "19"))
        assertEquals("That isn't a real date.", vm.birthdayMessage.value)
        assertNull(await { repo.person(kate.id).first() }!!.birthdayMonth)

        vm.edit(base.copy(month = 3, day = 14, year = "1990"))
        assertNull(vm.birthdayMessage.value)

        vm.save(base.copy(month = 3, day = null))
        assertEquals("That isn't a real date.", vm.birthdayMessage.value)
    }

    @Test fun draftSurvivesPersonRowChange() {
        val kate = (await { repo.addPerson("Kate", null, null) } as co.dbdigital.alfred.people.AddResult.Added).person
        val vm = PersonDetailViewModel(SavedStateHandle(mapOf("id" to kate.id)), repo, memory)
        val base = await { vm.draft.first { it != null } }!!

        vm.edit(base.copy(name = "Katie"))
        await { repo.updatePerson(kate.id, notes = "likes tea") }
        await { vm.baseline.first { it?.notes == "likes tea" } }

        assertEquals("Katie", vm.draft.value!!.name)
        assertEquals("", vm.draft.value!!.notes)
        assertTrue(vm.draft.value != vm.baseline.value)
    }

    @Test fun untouchedDraftFollowsRowChange() {
        val kate = (await { repo.addPerson("Kate", null, null) } as co.dbdigital.alfred.people.AddResult.Added).person
        val vm = PersonDetailViewModel(SavedStateHandle(mapOf("id" to kate.id)), repo, memory)
        await { vm.draft.first { it != null } }

        await { repo.updatePerson(kate.id, notes = "likes tea") }

        await { vm.draft.first { it?.notes == "likes tea" } }
        assertEquals(vm.baseline.value, vm.draft.value)
    }
}
