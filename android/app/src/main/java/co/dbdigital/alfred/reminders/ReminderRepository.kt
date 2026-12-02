package co.dbdigital.alfred.reminders

import co.dbdigital.alfred.lists.SyncEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Reminders cached in Room and synced by [SyncEngine], plus the phone-only notified keys and
 * birthday snoozes. Each edit writes a dirty row, bumps its local version and requests a sync;
 * an edit to a missing or cancelled reminder does nothing.
 */
class ReminderRepository(
    private val dao: ReminderDao,
    private val engine: SyncEngine,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Reminders not cancelled and not done, soonest fire time first (see [ReminderEntity.fireAt]). */
    val live: Flow<List<ReminderEntity>> =
        dao.live().map { rows -> rows.sortedWith(compareBy({ it.fireAt }, { it.id })) }

    /** The reminder in any state (cancelled ones included), or null if unknown. */
    suspend fun get(id: String): ReminderEntity? = dao.reminderRow(id)

    /**
     * Marks a one-off reminder done at [now]; a repeating one is not finished by this, it only
     * loses its snooze. Either way the snooze is cleared. A reminder already done stays as it is.
     */
    suspend fun markDone(id: String, now: Instant) {
        edit(id) { r ->
            when {
                r.doneAt != null -> null
                r.repeat == "none" -> r.copy(doneAt = now.toEpochMilli(), snoozedUntil = null)
                r.snoozedUntil == null -> null
                else -> r.copy(snoozedUntil = null)
            }
        }
    }

    suspend fun snooze(id: String, until: Instant) {
        edit(id) { it.copy(snoozedUntil = until.toEpochMilli()) }
    }

    /** Drops the snooze (it has fired); a reminder with none is left alone. */
    suspend fun clearSnooze(id: String) {
        edit(id) { r -> if (r.snoozedUntil == null) null else r.copy(snoozedUntil = null) }
    }

    /** Moves a repeating reminder to its next occurrence, clearing any snooze. */
    suspend fun advance(id: String, newDueLocal: LocalDateTime, newDueAt: Instant) {
        edit(id) { it.copy(dueLocal = newDueLocal.format(LOCAL_FORMAT), dueAt = newDueAt.toEpochMilli(), snoozedUntil = null) }
    }

    /** Cancels the reminder (a tombstone, like the server's). */
    suspend fun cancel(id: String) {
        edit(id) { it.copy(deletedAt = clock()) }
    }

    suspend fun wasNotified(key: String): Boolean = dao.isNotified(key)

    suspend fun markNotified(key: String, at: Instant) {
        dao.markNotified(NotifiedEntity(key, at.toEpochMilli()))
    }

    suspend fun birthdaySnoozes(): Map<String, Instant> =
        dao.birthdaySnoozes().associate { it.key to Instant.ofEpochMilli(it.until) }

    suspend fun snoozeBirthday(key: String, until: Instant) {
        dao.upsertBirthdaySnooze(BirthdaySnoozeEntity(key, until.toEpochMilli()))
    }

    suspend fun clearBirthdaySnooze(key: String) {
        dao.clearBirthdaySnooze(key)
    }

    private suspend fun edit(id: String, change: (ReminderEntity) -> ReminderEntity?) {
        if (dao.editReminder(id, clock(), change)) engine.requestSync()
    }

    private companion object {
        val LOCAL_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")
    }
}
