package co.dbdigital.alfred.reminders

import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import co.dbdigital.alfred.lists.SyncResponse
import co.dbdigital.alfred.lists.SyncTestEnv
import co.dbdigital.alfred.lists.serverReminder
import co.dbdigital.alfred.people.PeopleRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ReminderSchedulerTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var env: SyncTestEnv
    private lateinit var repo: ReminderRepository
    private lateinit var people: PeopleRepository
    private val now: Instant = toInstant(LocalDateTime.parse("2026-03-10T16:00"))

    private val set = mutableListOf<String>()
    private var saved = emptySet<String>()
    private var throwOn: String? = null
    private val alarms = object : Alarms {
        override fun set(planned: Planned) {
            if (planned.key == throwOn) throw IllegalStateException("Maximum limit of concurrent alarms 500 reached")
            set += planned.key
        }
        override fun cancel(key: String) {}
    }
    private val keys = object : PlannedKeys {
        override fun load() = saved
        override fun save(keys: Set<String>) { saved = keys }
    }

    @Before fun setUp() {
        env = SyncTestEnv(tmp)
        repo = ReminderRepository(env.db.reminderDao(), env.engine, clock = { env.now })
        people = PeopleRepository(env.db.peopleDao(), env.engine, clock = { env.now })
    }

    @After fun tearDown() = env.close()

    private fun ms(local: String) = toInstant(LocalDateTime.parse(local)).toEpochMilli()

    private fun scheduler() = ReminderScheduler(repo, people, alarms, keys, clock = { now })

    @Test fun onlyAlarmsWithinThirtyFiveDaysAreSet() = runBlocking {
        env.syncWith(
            SyncResponse(
                rev = 10,
                reminders = listOf(
                    serverReminder("NEAR", "a", 1, dueLocal = "2026-04-14T09:00", dueAt = ms("2026-04-14T09:00")),
                    serverReminder("FAR", "b", 1, dueLocal = "2026-04-15T17:00", dueAt = ms("2026-04-15T17:00")),
                ),
            ),
        )

        scheduler().rescheduleAll()

        assertEquals(listOf(reminderKey("NEAR", ms("2026-04-14T09:00"))), set)
        assertEquals(setOf(reminderKey("NEAR", ms("2026-04-14T09:00"))), saved)
    }

    @Test fun oneAlarmFailingDoesNotStopTheRest() = runBlocking {
        env.syncWith(
            SyncResponse(
                rev = 10,
                reminders = listOf(
                    serverReminder("A", "a", 1, dueLocal = "2026-03-11T09:00", dueAt = ms("2026-03-11T09:00")),
                    serverReminder("B", "b", 1, dueLocal = "2026-03-12T09:00", dueAt = ms("2026-03-12T09:00")),
                ),
            ),
        )
        throwOn = reminderKey("A", ms("2026-03-11T09:00"))

        scheduler().rescheduleAll()

        assertEquals(listOf(reminderKey("B", ms("2026-03-12T09:00"))), set)
    }

    @Test fun keysWithTheSameHashCodeGetTheirOwnAlarms() {
        // "Aa" and "BB" share a hashCode, so these two keys do as well.
        val a = reminderKey("Aa", 1)
        val b = reminderKey("BB", 1)
        assertEquals(a.hashCode(), b.hashCode())
        val context = ApplicationProvider.getApplicationContext<Application>()
        val android = AndroidAlarms(context)

        android.set(Planned.Reminder(a, now.plusSeconds(60), "Aa"))
        android.set(Planned.Reminder(b, now.plusSeconds(120), "BB"))

        val manager = context.getSystemService(AlarmManager::class.java)
        assertEquals(2, shadowOf(manager).scheduledAlarms.size)
        android.cancel(a)
        assertEquals(1, shadowOf(manager).scheduledAlarms.size)
    }

    @Test fun notificationsWithTheSameKeyHashCodeDoNotReplaceEachOther() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        ReminderNotifier.createChannels(context)
        val notifier = ReminderNotifier(context)
        fun reminder(id: String) = ReminderEntity(
            id = id, text = id, anchorLocal = "2026-03-10T16:00", dueLocal = "2026-03-10T16:00",
            dueAt = 1, repeat = "none", personId = null, snoozedUntil = null, doneAt = null,
            rev = 1, createdAt = 0, updatedAt = 0, deletedAt = null,
        )

        notifier.showReminder(reminder("Aa"), null)
        notifier.showReminder(reminder("BB"), null)

        val shadow = shadowOf(context.getSystemService(NotificationManager::class.java))
        val posted = shadow.allNotifications
        assertEquals(2, posted.size)
        assertNotEquals(posted[0].contentIntent, posted[1].contentIntent)
        assertNotEquals(posted[0].actions[0].actionIntent, posted[1].actions[0].actionIntent)
        notifier.cancel(reminderKey("Aa", 1))
        assertEquals(1, shadow.allNotifications.size)
    }
}
