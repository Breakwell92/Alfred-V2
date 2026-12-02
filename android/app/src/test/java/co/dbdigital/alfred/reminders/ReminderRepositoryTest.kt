package co.dbdigital.alfred.reminders

import android.app.Application
import co.dbdigital.alfred.lists.SyncResponse
import co.dbdigital.alfred.lists.SyncTestEnv
import co.dbdigital.alfred.lists.serverReminder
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
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ReminderRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var env: SyncTestEnv
    private lateinit var repo: ReminderRepository

    @Before fun setUp() {
        env = SyncTestEnv(tmp)
        repo = ReminderRepository(env.db.reminderDao(), env.engine, clock = { env.now })
    }

    @After fun tearDown() = env.close()

    /** A clean one-off reminder R1 (rev 1) from the server. */
    private suspend fun seedOneOff(snoozedUntil: Long? = null) {
        env.syncWith(SyncResponse(rev = 1, reminders = listOf(serverReminder("R1", "call mum", 1, snoozedUntil = snoozedUntil))))
        env.enqueued = 0
    }

    @Test fun markDone_setsDoneAtAndDirty() = runBlocking {
        seedOneOff(snoozedUntil = 5_000)
        val before = repo.get("R1")!!

        repo.markDone("R1", Instant.ofEpochMilli(7_777))

        val r = repo.get("R1")!!
        assertEquals(7_777L, r.doneAt)
        assertNull(r.snoozedUntil)
        assertTrue(r.dirty)
        assertEquals(before.localVersion + 1, r.localVersion)
        assertEquals(1, env.enqueued)
        assertTrue(repo.live.first().isEmpty())
    }

    @Test fun markDone_onTombstoned_isNoOp() = runBlocking {
        env.syncWith(SyncResponse(rev = 2, reminders = listOf(serverReminder("R1", "x", 2, deletedAt = 99))))
        env.enqueued = 0

        repo.markDone("R1", Instant.ofEpochMilli(7_777))
        repo.markDone("missing", Instant.ofEpochMilli(7_777))

        val r = repo.get("R1")!!
        assertNull(r.doneAt)
        assertFalse(r.dirty)
        assertEquals(0, env.enqueued)
    }

    @Test fun markDone_twice_isHarmless() = runBlocking {
        seedOneOff()

        repo.markDone("R1", Instant.ofEpochMilli(7_000))
        val first = repo.get("R1")!!
        repo.markDone("R1", Instant.ofEpochMilli(8_000))

        assertEquals(first, repo.get("R1"))
        assertEquals(7_000L, repo.get("R1")!!.doneAt)
    }

    @Test fun snooze_setsUntil() = runBlocking {
        seedOneOff()

        repo.snooze("R1", Instant.ofEpochMilli(4_000_000))

        val r = repo.get("R1")!!
        assertEquals(4_000_000L, r.snoozedUntil)
        assertTrue(r.dirty)
        assertEquals(1, env.enqueued)
    }

    @Test fun advance_clearsSnooze() = runBlocking {
        env.syncWith(
            SyncResponse(
                rev = 1,
                reminders = listOf(serverReminder("R1", "bins", 1, repeat = "weekly", snoozedUntil = 5_000)),
            ),
        )

        repo.advance("R1", LocalDateTime.of(2027, 1, 1, 9, 0), Instant.ofEpochMilli(9_000_000))

        val r = repo.get("R1")!!
        assertEquals("2027-01-01T09:00", r.dueLocal)
        assertEquals(9_000_000L, r.dueAt)
        assertEquals("2026-12-25T09:00", r.anchorLocal)
        assertNull(r.snoozedUntil)
        assertTrue(r.dirty)
    }

    @Test fun cancel_tombstonesAndHidesFromLive() = runBlocking {
        seedOneOff()

        repo.cancel("R1")

        assertNotNull(repo.get("R1")!!.deletedAt)
        assertTrue(repo.live.first().isEmpty())
    }

    @Test fun live_ordersByFireTime() = runBlocking {
        env.syncWith(
            SyncResponse(
                rev = 4,
                reminders = listOf(
                    serverReminder("A", "plain", 1, dueAt = 3_000),
                    serverReminder("B", "snoozed one-off", 2, dueAt = 1_000, snoozedUntil = 4_000),
                    serverReminder("C", "snoozed repeating", 3, dueAt = 5_000, repeat = "daily", snoozedUntil = 2_000),
                    serverReminder("D", "done", 4, dueAt = 100, doneAt = 50),
                ),
            ),
        )

        // A fires at 3000, B at 4000 (snooze wins for one-offs), C at min(2000, 5000) = 2000.
        assertEquals(listOf("C", "A", "B"), repo.live.first().map { it.id })
    }

    @Test fun notifiedKeysPersist() = runBlocking {
        assertFalse(repo.wasNotified("r:R1:1000"))

        repo.markNotified("r:R1:1000", Instant.ofEpochMilli(1_001))
        repo.markNotified("r:R1:1000", Instant.ofEpochMilli(1_002))

        assertTrue(repo.wasNotified("r:R1:1000"))
        assertFalse(repo.wasNotified("r:R1:2000"))
        assertEquals(0, env.enqueued)
    }

    @Test fun birthdaySnoozesRoundTrip() = runBlocking {
        repo.snoozeBirthday("b:P1:2027-03-14:day", Instant.ofEpochMilli(5_000))
        repo.snoozeBirthday("b:P2:2027-03-20:headsup", Instant.ofEpochMilli(6_000))
        assertEquals(
            mapOf("b:P1:2027-03-14:day" to Instant.ofEpochMilli(5_000), "b:P2:2027-03-20:headsup" to Instant.ofEpochMilli(6_000)),
            repo.birthdaySnoozes(),
        )

        repo.snoozeBirthday("b:P1:2027-03-14:day", Instant.ofEpochMilli(9_000))
        repo.clearBirthdaySnooze("b:P2:2027-03-20:headsup")

        assertEquals(mapOf("b:P1:2027-03-14:day" to Instant.ofEpochMilli(9_000)), repo.birthdaySnoozes())
    }

    @Test fun incomingTombstoneBeatsDirtyDone() = runBlocking {
        seedOneOff()

        // Dan marks R1 done while a push is in flight, so it is still dirty (newer local
        // version) when the response, which has R1 cancelled, is applied.
        var edited = false
        env.api.handler = {
            if (!edited) {
                edited = true
                repo.markDone("R1", Instant.ofEpochMilli(7_000))
                assertTrue(repo.get("R1")!!.dirty)
                SyncResponse(rev = 3, reminders = listOf(serverReminder("R1", "call mum", 3, deletedAt = 500)))
            } else {
                SyncResponse(rev = 3)
            }
        }
        env.engine.sync()

        val r = repo.get("R1")!!
        assertEquals(500L, r.deletedAt)
        assertNull(r.doneAt)
        assertTrue(repo.live.first().isEmpty())
    }

    @Test fun preM4ServerKeepsRemindersDirtyAndM4ServerClearsThem() = runBlocking {
        seedOneOff()
        repo.snooze("R1", Instant.ofEpochMilli(4_000_000))

        env.api.m2Server = true
        env.syncWith(SyncResponse(rev = 2))
        assertTrue(repo.get("R1")!!.dirty)

        env.api.m2Server = false
        env.syncWith(SyncResponse(rev = 3))
        assertFalse(repo.get("R1")!!.dirty)
        assertEquals(1, env.api.calls.last().batch.reminders.size)
    }
}
