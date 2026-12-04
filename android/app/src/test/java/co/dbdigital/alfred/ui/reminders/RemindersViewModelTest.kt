package co.dbdigital.alfred.ui.reminders

import android.app.Application
import co.dbdigital.alfred.lists.SyncResponse
import co.dbdigital.alfred.lists.SyncTestEnv
import co.dbdigital.alfred.lists.serverReminder
import co.dbdigital.alfred.reminders.ReminderRepository
import co.dbdigital.alfred.reminders.toInstant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDateTime

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RemindersViewModelTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var env: SyncTestEnv
    private lateinit var repo: ReminderRepository

    // Wednesday 2 Dec 2026, 12:00 in London (GMT).
    private val now: Instant = toInstant(LocalDateTime.parse("2026-12-02T12:00"))

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        env = SyncTestEnv(tmp)
        repo = ReminderRepository(env.db.reminderDao(), env.engine, clock = { env.now })
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
        env.close()
    }

    private fun <T> await(block: suspend () -> T): T = runBlocking { withTimeout(5_000) { block() } }

    private fun reminder(id: String, text: String, due: String, repeat: String = "none") = serverReminder(
        id, text, 1, dueLocal = due, dueAt = toInstant(LocalDateTime.parse(due)).toEpochMilli(), repeat = repeat,
    )

    private fun seed(vararg rows: co.dbdigital.alfred.lists.SyncReminder) {
        await { env.syncWith(SyncResponse(rev = 1, reminders = rows.toList())) }
    }

    private fun vm() = RemindersViewModel(repo) { now }

    @Test fun overdueFirst() {
        seed(
            reminder("A", "later", "2026-12-03T16:00"),
            reminder("B", "missed", "2026-12-01T09:00"),
            reminder("C", "today", "2026-12-02T18:00"),
        )

        val rows = await { vm().rows.first { it.size == 3 } }

        assertEquals(listOf("missed", "today", "later"), rows.map { it.text })
        assertEquals(listOf(true, false, false), rows.map { it.overdue })
    }

    @Test fun labels() {
        seed(
            reminder("A", "today", "2026-12-02T09:00"),
            reminder("B", "tomorrow", "2026-12-03T16:00"),
            reminder("C", "far", "2027-03-14T09:00", repeat = "weekly"),
        )

        val rows = await { vm().rows.first { it.size == 3 } }.associateBy { it.id }

        assertEquals("Wed 2 Dec · 09:00", rows.getValue("A").whenLabel)
        assertNull(rows.getValue("A").repeatLabel)
        assertEquals("Thu 3 Dec · 16:00", rows.getValue("B").whenLabel)
        assertEquals("Sun 14 Mar · 09:00", rows.getValue("C").whenLabel)
        assertEquals("weekly", rows.getValue("C").repeatLabel)
    }

    @Test fun oneOff_hasNoRepeatSuffix() {
        seed(reminder("A", "call mum", "2026-12-03T16:00", repeat = "none"))

        val row = await { vm().rows.first { it.size == 1 } }.single()

        assertNull(row.repeatLabel)
        assertEquals("Thu 3 Dec · 16:00", listOfNotNull(row.whenLabel, row.repeatLabel).joinToString(" · "))
    }

    @Test fun emptyMessage() {
        assertEquals("No reminders. Ask Alfred to remind you of something.", NO_REMINDERS_MESSAGE)
    }

    @Test fun tapOneOff_marksDone() {
        seed(reminder("A", "call mum", "2026-12-03T16:00"))
        val vm = vm()
        await { vm.rows.first { it.size == 1 } }

        vm.tap("A")

        await { vm.rows.first { it.isEmpty() } }
        assertNotNull(await { repo.get("A") }!!.doneAt)
    }

    @Test fun tapRepeating_advances() {
        // Weekly, due yesterday: tapping skips to the first occurrence after now.
        seed(reminder("A", "bins", "2026-12-01T09:00", repeat = "weekly"))
        val vm = vm()
        await { vm.rows.first { it.size == 1 } }

        vm.tap("A")

        val r = await { vm.rows.first { it.single().whenLabel != "Tue 1 Dec · 09:00" } }.single()
        assertEquals("Tue 8 Dec · 09:00", r.whenLabel)
        assertEquals(false, r.overdue)
        val stored = await { repo.get("A") }!!
        assertEquals("2026-12-08T09:00", stored.dueLocal)
        assertNull(stored.doneAt)
    }

    @Test fun tapRepeating_notYetDue_skipsToNext() {
        seed(reminder("A", "bins", "2026-12-03T09:00", repeat = "daily"))
        val vm = vm()
        await { vm.rows.first { it.size == 1 } }

        vm.tap("A")

        await { vm.rows.first { it.single().whenLabel == "Fri 4 Dec · 09:00" } }
        assertEquals("2026-12-04T09:00", await { repo.get("A") }!!.dueLocal)
    }

    @Test fun swipe_cancels() {
        seed(reminder("A", "call mum", "2026-12-03T16:00"), reminder("B", "keep", "2026-12-04T16:00"))
        val vm = vm()
        await { vm.rows.first { it.size == 2 } }

        vm.cancel("A")

        assertEquals(listOf("keep"), await { vm.rows.first { it.size == 1 } }.map { it.text })
        assertNotNull(await { repo.get("A") }!!.deletedAt)
    }

    @Test fun tapRepeating_replansAlarmViaObserver() {
        seed(reminder("A", "bins", "2026-12-01T09:00", repeat = "weekly"))
        val alarms = object : co.dbdigital.alfred.reminders.Alarms {
            val set = java.util.concurrent.CopyOnWriteArrayList<co.dbdigital.alfred.reminders.Planned>()
            override fun set(planned: co.dbdigital.alfred.reminders.Planned) { set.add(planned) }
            override fun cancel(key: String) {}
        }
        val keys = object : co.dbdigital.alfred.reminders.PlannedKeys {
            var saved = emptySet<String>()
            override fun load() = saved
            override fun save(keys: Set<String>) { saved = keys }
        }
        val people = co.dbdigital.alfred.people.PeopleRepository(env.db.peopleDao(), env.engine, clock = { env.now })
        val scheduler = co.dbdigital.alfred.reminders.ReminderScheduler(repo, people, alarms, keys, clock = { now })
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default)
        try {
            scheduler.observe(scope)
            val vm = vm()
            await { vm.rows.first { it.size == 1 } }

            vm.tap("A")

            val expected = toInstant(LocalDateTime.parse("2026-12-08T09:00")).toEpochMilli()
            await {
                while (alarms.set.none { it.at.toEpochMilli() == expected }) kotlinx.coroutines.delay(50)
            }
        } finally {
            scope.cancel()
        }
    }
}
