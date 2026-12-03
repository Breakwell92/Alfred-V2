package co.dbdigital.alfred.reminders

import android.app.Application
import co.dbdigital.alfred.lists.GiftIdeaEntity
import co.dbdigital.alfred.lists.PersonEntity
import co.dbdigital.alfred.lists.SyncResponse
import co.dbdigital.alfred.lists.SyncTestEnv
import co.dbdigital.alfred.lists.serverReminder
import co.dbdigital.alfred.people.AddResult
import co.dbdigital.alfred.people.Birthday
import co.dbdigital.alfred.people.PeopleRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime

private class FakeNotifier : Notifier {
    val reminders = mutableListOf<Pair<ReminderEntity, PersonEntity?>>()
    class Shown(val person: PersonEntity, val date: LocalDate, val kind: BirthdayKind, val gifts: List<GiftIdeaEntity>)
    val birthdays = mutableListOf<Shown>()
    val cancelled = mutableListOf<String>()

    var showDelayMs = 0L
    /** False as if notifications were turned off: nothing is posted. */
    var enabled = true
    override fun showReminder(r: ReminderEntity, person: PersonEntity?): Boolean {
        if (!enabled) return false
        if (showDelayMs > 0) Thread.sleep(showDelayMs)
        synchronized(reminders) { reminders += r to person }
        return true
    }
    override fun showBirthday(p: PersonEntity, date: LocalDate, kind: BirthdayKind, gifts: List<GiftIdeaEntity>): Boolean {
        if (!enabled) return false
        birthdays += Shown(p, date, kind, gifts)
        return true
    }
    override fun cancel(key: String) { cancelled += key }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FireHandlerTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var env: SyncTestEnv
    private lateinit var repo: ReminderRepository
    private lateinit var people: PeopleRepository
    private lateinit var notifier: FakeNotifier
    private lateinit var handler: FireHandler
    private var headsUp = 7

    private val now: Instant = toInstant(LocalDateTime.parse("2026-03-10T16:00"))
    private val nowMs = now.toEpochMilli()

    @Before fun setUp() {
        env = SyncTestEnv(tmp)
        repo = ReminderRepository(env.db.reminderDao(), env.engine, clock = { env.now })
        people = PeopleRepository(env.db.peopleDao(), env.engine, clock = { env.now })
        notifier = FakeNotifier()
        handler = FireHandler(repo, people, notifier, clock = { now }, headsUpDays = { headsUp })
    }

    @After fun tearDown() = env.close()

    private suspend fun seed(vararg r: co.dbdigital.alfred.lists.SyncReminder) {
        env.syncWith(SyncResponse(rev = 10, reminders = r.toList()))
        env.enqueued = 0
    }

    private fun oneOff(snoozedUntil: Long? = null, deletedAt: Long? = null, dueAt: Long = nowMs, personId: String? = null) =
        serverReminder("R1", "call mum", 1, dueLocal = "2026-03-10T16:00", dueAt = dueAt, snoozedUntil = snoozedUntil, deletedAt = deletedAt, personId = personId)

    private fun key(id: String, at: Long) = reminderKey(id, at)

    private suspend fun addPerson(name: String = "Kate", birthday: Birthday? = Birthday(3, 14, 1986)): PersonEntity =
        (people.addPerson(name, null, birthday) as AddResult.Added).person

    private fun headsUpKey(p: PersonEntity, date: String = "2026-03-14") = birthdayKey(p.id, LocalDate.parse(date), BirthdayKind.HeadsUp)

    // --- reminders firing

    @Test fun fire_oneOff_showsAndMarksNotified() = runBlocking {
        seed(oneOff())

        handler.onFire(key("R1", nowMs))

        assertEquals(1, notifier.reminders.size)
        assertEquals("call mum", notifier.reminders[0].first.text)
        assertTrue(repo.wasNotified(key("R1", nowMs)))
        assertNull(repo.get("R1")!!.doneAt)
    }

    @Test fun fire_twice_showsOnce() = runBlocking {
        seed(oneOff())

        handler.onFire(key("R1", nowMs))
        handler.onFire(key("R1", nowMs))

        assertEquals(1, notifier.reminders.size)
    }

    @Test fun fire_concurrentCalls_showOnce() = runBlocking {
        seed(oneOff())
        notifier.showDelayMs = 100

        listOf(
            async(Dispatchers.Default) { handler.onFire(key("R1", nowMs)) },
            async(Dispatchers.Default) { handler.onFire(key("R1", nowMs)) },
        ).awaitAll()

        assertEquals(1, notifier.reminders.size)
    }

    @Test fun fire_repeating_advancesToNextFuture() = runBlocking {
        val oldDue = toInstant(LocalDateTime.parse("2026-03-07T16:00")).toEpochMilli()
        seed(serverReminder("R1", "bins", 1, dueLocal = "2026-03-07T16:00", dueAt = oldDue, repeat = "daily"))

        handler.onFire(key("R1", oldDue))

        assertEquals(1, notifier.reminders.size)
        val r = repo.get("R1")!!
        assertEquals("2026-03-11T16:00", r.dueLocal)
        assertEquals(toInstant(LocalDateTime.parse("2026-03-11T16:00")).toEpochMilli(), r.dueAt)
        assertNull(r.doneAt)
        assertNull(r.snoozedUntil)
    }

    @Test fun fire_afterTombstone_showsNothing() = runBlocking {
        seed(oneOff(deletedAt = 99))

        handler.onFire(key("R1", nowMs))
        handler.onFire(key("missing", nowMs))
        handler.onFire("garbage")

        assertTrue(notifier.reminders.isEmpty())
        assertFalse(repo.wasNotified(key("R1", nowMs)))
    }

    @Test fun fire_done_showsNothing() = runBlocking {
        seed(serverReminder("R1", "x", 1, dueAt = nowMs, doneAt = 5))

        handler.onFire(key("R1", nowMs))

        assertTrue(notifier.reminders.isEmpty())
    }

    @Test fun fire_staleKeyAfterReschedule_showsNothing() = runBlocking {
        // Snoozed after the alarm was set: the live fire time is the snooze, not the old due time.
        val snoozeAt = nowMs + 3_600_000
        seed(oneOff(snoozedUntil = snoozeAt))

        handler.onFire(key("R1", nowMs))

        assertTrue(notifier.reminders.isEmpty())
        assertEquals(snoozeAt, repo.get("R1")!!.snoozedUntil)
    }

    @Test fun fire_snoozedOneOff_showsAndClearsSnooze() = runBlocking {
        seed(oneOff(snoozedUntil = nowMs, dueAt = nowMs - 7_200_000))

        handler.onFire(key("R1", nowMs))

        assertEquals(1, notifier.reminders.size)
        val r = repo.get("R1")!!
        assertNull(r.snoozedUntil)
        assertNull(r.doneAt)
        assertTrue(repo.wasNotified(key("R1", nowMs)))
    }

    @Test fun fire_snoozedRepeating_clearsSnoozeButKeepsSeries() = runBlocking {
        val due = toInstant(LocalDateTime.parse("2026-03-11T16:00")).toEpochMilli()
        seed(serverReminder("R1", "bins", 1, dueLocal = "2026-03-11T16:00", dueAt = due, repeat = "daily", snoozedUntil = nowMs))

        handler.onFire(key("R1", nowMs))

        assertEquals(1, notifier.reminders.size)
        val r = repo.get("R1")!!
        assertNull(r.snoozedUntil)
        assertEquals("2026-03-11T16:00", r.dueLocal)
        assertEquals(due, r.dueAt)
    }

    /** A reschedule as the app runs one, with due-now keys going straight to the handler. */
    private suspend fun reschedule() {
        val alarms = object : Alarms {
            override fun set(planned: Planned) {}
            override fun cancel(key: String) {}
        }
        val keys = object : PlannedKeys {
            override fun load() = emptySet<String>()
            override fun save(keys: Set<String>) {}
        }
        ReminderScheduler(repo, people, alarms, keys, headsUpDays = { headsUp }, onDueNow = { handler.onFire(it) }, clock = { now })
            .rescheduleAll()
    }

    @Test fun fire_oneOffSnoozedBeforeDue_showsOnceAtSnoozeTime() = runBlocking {
        // Due 15:30, snoozed by voice before then to 16:00 (now): it never showed at 15:30.
        val due = nowMs - 1_800_000
        seed(oneOff(snoozedUntil = nowMs, dueAt = due))

        handler.onFire(key("R1", nowMs))
        reschedule()

        assertEquals(1, notifier.reminders.size)
        assertTrue(repo.wasNotified(key("R1", due)))
        assertNull(repo.get("R1")!!.snoozedUntil)
    }

    @Test fun fire_repeatingSnoozeFiredLate_showsOnceAndAdvances() = runBlocking {
        // Daily at 15:00, snoozed to 14:00; the phone was off and the alarm lands at 16:00.
        val due = toInstant(LocalDateTime.parse("2026-03-10T15:00")).toEpochMilli()
        val snoozed = toInstant(LocalDateTime.parse("2026-03-10T14:00")).toEpochMilli()
        seed(serverReminder("R1", "pills", 1, dueLocal = "2026-03-10T15:00", dueAt = due, repeat = "daily", snoozedUntil = snoozed))

        handler.onFire(key("R1", snoozed))
        reschedule()

        assertEquals(1, notifier.reminders.size)
        val r = repo.get("R1")!!
        assertEquals("2026-03-11T15:00", r.dueLocal)
        assertNull(r.snoozedUntil)
    }

    @Test fun fire_withNotificationsOff_leavesReminderUnconsumed() = runBlocking {
        val oldDue = toInstant(LocalDateTime.parse("2026-03-07T16:00")).toEpochMilli()
        seed(oneOff(), serverReminder("R2", "bins", 1, dueLocal = "2026-03-07T16:00", dueAt = oldDue, repeat = "daily"))
        notifier.enabled = false

        handler.onFire(key("R1", nowMs))
        handler.onFire(key("R2", oldDue))

        assertFalse(repo.wasNotified(key("R1", nowMs)))
        assertFalse(repo.wasNotified(key("R2", oldDue)))
        assertEquals("2026-03-07T16:00", repo.get("R2")!!.dueLocal)

        notifier.enabled = true
        handler.onFire(key("R1", nowMs))
        assertEquals(1, notifier.reminders.size)
        assertTrue(repo.wasNotified(key("R1", nowMs)))
    }

    @Test fun fire_birthdayWithNotificationsOff_leavesKeyUnconsumed() = runBlocking {
        val kate = addPerson()
        notifier.enabled = false

        handler.onFire(headsUpKey(kate))

        assertFalse(repo.wasNotified(headsUpKey(kate)))
    }

    @Test fun fire_reminderWithPerson_passesPerson() = runBlocking {
        val kate = addPerson()
        seed(oneOff(personId = kate.id))

        handler.onFire(key("R1", nowMs))

        assertEquals(kate.id, notifier.reminders.single().second?.id)
    }

    // --- birthdays

    @Test fun fire_birthday_deletedPerson_showsNothing() = runBlocking {
        val kate = addPerson()
        people.deletePerson(kate.id)

        handler.onFire(headsUpKey(kate))

        assertTrue(notifier.birthdays.isEmpty())
        assertFalse(repo.wasNotified(headsUpKey(kate)))
    }

    @Test fun fire_birthday_changedDate_showsNothing() = runBlocking {
        val kate = addPerson()
        people.updatePerson(kate.id, birthday = Birthday(4, 2, 1986))

        handler.onFire(headsUpKey(kate))

        assertTrue(notifier.birthdays.isEmpty())
    }

    @Test fun fire_birthday_noBirthdayAnyMore_showsNothing() = runBlocking {
        val kate = addPerson()
        people.updatePerson(kate.id, clearBirthday = true)

        handler.onFire(headsUpKey(kate))

        assertTrue(notifier.birthdays.isEmpty())
    }

    @Test fun fire_headsUp_passesThreeUnboughtGifts() = runBlocking {
        val kate = addPerson()
        for (g in listOf("book", "scarf", "mug", "plant", "candle")) people.addGiftIdea(kate.id, g)
        val ideas = people.giftIdeas(kate.id).first()
        people.setBought(ideas.first { it.idea == "book" }.id, true)
        people.deleteGiftIdea(ideas.first { it.idea == "scarf" }.id)

        handler.onFire(headsUpKey(kate))

        val shown = notifier.birthdays.single()
        assertEquals(BirthdayKind.HeadsUp, shown.kind)
        assertEquals(LocalDate.parse("2026-03-14"), shown.date)
        assertEquals(3, shown.gifts.size)
        assertTrue(shown.gifts.none { it.bought || it.deletedAt != null })
        assertTrue(repo.wasNotified(headsUpKey(kate)))
    }

    @Test fun fire_headsUp_whenTurnedOff_showsNothing() = runBlocking {
        val kate = addPerson()
        headsUp = 0

        handler.onFire(headsUpKey(kate))

        assertTrue(notifier.birthdays.isEmpty())
    }

    @Test fun fire_birthdayDay_showsWithNoGifts() = runBlocking {
        val kate = addPerson()
        people.addGiftIdea(kate.id, "book")
        val key = birthdayKey(kate.id, LocalDate.parse("2026-03-14"), BirthdayKind.Day)

        handler.onFire(key)
        handler.onFire(key)

        val shown = notifier.birthdays.single()
        assertEquals(BirthdayKind.Day, shown.kind)
        assertTrue(shown.gifts.isEmpty())
    }

    @Test fun fire_snoozedBirthday_showsAgainAndClearsSnooze() = runBlocking {
        val kate = addPerson()
        val key = headsUpKey(kate)
        handler.onFire(key)
        repo.snoozeBirthday(key, now)

        handler.onFire(key)

        assertEquals(2, notifier.birthdays.size)
        assertTrue(repo.birthdaySnoozes().isEmpty())
        handler.onFire(key)
        assertEquals(2, notifier.birthdays.size)
    }

    @Test fun fire_prunesBirthdaySnoozesFromPastDates() = runBlocking {
        val kate = addPerson()
        val old = birthdayKey(kate.id, LocalDate.parse("2025-03-14"), BirthdayKind.Day)
        repo.snoozeBirthday(old, now)
        seed(oneOff())

        handler.onFire(key("R1", nowMs))

        assertTrue(repo.birthdaySnoozes().isEmpty())
    }

    // --- Done and Snooze

    @Test fun done_oneOff_setsDone() = runBlocking {
        seed(oneOff())
        val k = key("R1", nowMs)

        handler.onDone(k)

        assertEquals(nowMs, repo.get("R1")!!.doneAt)
        assertEquals(listOf(k), notifier.cancelled)
    }

    @Test fun done_repeating_onlyCancels() = runBlocking {
        val due = toInstant(LocalDateTime.parse("2026-03-11T16:00")).toEpochMilli()
        seed(serverReminder("R1", "bins", 1, dueLocal = "2026-03-11T16:00", dueAt = due, repeat = "daily"))
        val k = key("R1", nowMs)
        val before = repo.get("R1")!!

        handler.onDone(k)

        assertEquals(before, repo.get("R1"))
        assertEquals(listOf(k), notifier.cancelled)
    }

    @Test fun done_onDeleted_noCrash() = runBlocking {
        seed(oneOff(deletedAt = 99))
        val k = key("R1", nowMs)

        handler.onDone(k)
        handler.onDone(key("missing", 1))
        handler.onDone("garbage")

        assertNull(repo.get("R1")!!.doneAt)
        assertEquals(listOf(k, key("missing", 1), "garbage"), notifier.cancelled)
    }

    @Test fun snooze_reminder_sixtyMinutes() = runBlocking {
        seed(oneOff())
        val k = key("R1", nowMs)

        handler.onSnooze(k)

        assertEquals(nowMs + 3_600_000, repo.get("R1")!!.snoozedUntil)
        assertEquals(listOf(k), notifier.cancelled)
    }

    @Test fun snooze_birthday_isLocal() = runBlocking {
        val kate = addPerson()
        val k = headsUpKey(kate)
        env.enqueued = 0

        handler.onSnooze(k)

        assertEquals(mapOf(k to now.plusSeconds(3_600)), repo.birthdaySnoozes())
        assertEquals(listOf(k), notifier.cancelled)
        assertEquals(0, env.enqueued)
        assertNotNull(people.person(kate.id).first())
    }
}
