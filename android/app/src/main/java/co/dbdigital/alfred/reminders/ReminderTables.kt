package co.dbdigital.alfred.reminders

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/*
 * M4 tables. Reminders mirror the server's columns plus the same sync bookkeeping as the
 * other synced entities (`dirty`, `local_version`; see SyncDao). The notified and birthday
 * snooze tables are phone-only and never synced.
 *
 * Times are epoch ms. [anchorLocal] and [dueLocal] are naive London "YYYY-MM-DDTHH:MM";
 * [dueLocal] is the source of truth and [dueAt] is derived from it. [repeat] is one of
 * none, daily, weekly, monthly, yearly.
 */
@Entity(tableName = "reminders")
data class ReminderEntity(
    @PrimaryKey val id: String,
    val text: String,
    @ColumnInfo(name = "anchor_local") val anchorLocal: String,
    @ColumnInfo(name = "due_local") val dueLocal: String,
    @ColumnInfo(name = "due_at") val dueAt: Long,
    val repeat: String,
    @ColumnInfo(name = "person_id") val personId: String?,
    @ColumnInfo(name = "snoozed_until") val snoozedUntil: Long?,
    @ColumnInfo(name = "done_at") val doneAt: Long?,
    val rev: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "deleted_at") val deletedAt: Long?,
    val dirty: Boolean = false,
    @ColumnInfo(name = "local_version") val localVersion: Long = 0,
) {
    /**
     * When this reminder next fires: [dueAt] with no snooze; the snooze for a one-off (its
     * [dueAt] is already past once it has fired); the earlier of the two for a repeating one.
     */
    val fireAt: Long
        get() = when {
            snoozedUntil == null -> dueAt
            repeat == "none" -> snoozedUntil
            else -> minOf(snoozedUntil, dueAt)
        }
}

/** A notification already shown, so a re-run of the scheduler doesn't show it twice. */
@Entity(tableName = "reminder_notified")
data class NotifiedEntity(
    @PrimaryKey val key: String,
    @ColumnInfo(name = "fired_at") val firedAt: Long,
)

/** A snoozed birthday notification (birthdays are not rows, so their snooze is by key). */
@Entity(tableName = "birthday_snooze")
data class BirthdaySnoozeEntity(
    @PrimaryKey val key: String,
    val until: Long,
)

@Dao
abstract class ReminderDao {
    @Query("SELECT * FROM reminders WHERE deleted_at IS NULL AND done_at IS NULL")
    abstract fun live(): Flow<List<ReminderEntity>>

    /** The row in any state (tombstones included). */
    @Query("SELECT * FROM reminders WHERE id = :id")
    abstract suspend fun reminderRow(id: String): ReminderEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertReminder(reminder: ReminderEntity)

    @Update protected abstract suspend fun update(reminder: ReminderEntity)

    /**
     * Applies [change] to a live (not tombstoned) reminder as a local edit (dirty, new local
     * version). [change] returns null for "nothing to change"; returns false when nothing was
     * written.
     */
    @Transaction
    open suspend fun editReminder(id: String, now: Long, change: (ReminderEntity) -> ReminderEntity?): Boolean {
        val current = reminderRow(id)?.takeIf { it.deletedAt == null } ?: return false
        val changed = change(current) ?: return false
        update(changed.copy(updatedAt = now, dirty = true, localVersion = current.localVersion + 1))
        return true
    }

    @Query("SELECT EXISTS(SELECT 1 FROM reminder_notified WHERE `key` = :key)")
    abstract suspend fun isNotified(key: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun markNotified(notified: NotifiedEntity)

    @Query("SELECT * FROM birthday_snooze")
    abstract suspend fun birthdaySnoozes(): List<BirthdaySnoozeEntity>

    @Upsert abstract suspend fun upsertBirthdaySnooze(snooze: BirthdaySnoozeEntity)

    @Query("DELETE FROM birthday_snooze WHERE `key` = :key")
    abstract suspend fun clearBirthdaySnooze(key: String)
}
