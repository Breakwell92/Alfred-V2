package co.dbdigital.alfred.lists

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import co.dbdigital.alfred.reminders.BirthdaySnoozeEntity
import co.dbdigital.alfred.reminders.NotifiedEntity
import co.dbdigital.alfred.reminders.ReminderDao
import co.dbdigital.alfred.reminders.ReminderEntity
import kotlinx.coroutines.flow.Flow

/** A list as cached from the server. Lists are never edited on the phone in M2. */
@Entity(tableName = "lists")
data class ListEntity(
    @PrimaryKey val id: String,
    val name: String,
    val rev: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "deleted_at") val deletedAt: Long?,
)

/**
 * An item mirroring the server's columns, plus local sync bookkeeping:
 * - [dirty]: changed locally and not yet confirmed by a push.
 * - [localVersion]: bumped on every local edit, so a sync can tell whether a row was
 *   edited again after its push started (then it must stay dirty).
 */
@Entity(tableName = "items", indices = [Index("list_id")])
data class ItemEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "list_id") val listId: String,
    val text: String,
    val done: Boolean,
    @ColumnInfo(name = "due_date") val dueDate: String?,
    val notes: String?,
    val position: Double,
    val rev: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "deleted_at") val deletedAt: Long?,
    val dirty: Boolean = false,
    @ColumnInfo(name = "local_version") val localVersion: Long = 0,
)

/** One row of the lists overview. */
data class ListSummary(val id: String, val name: String, val openCount: Int)

@Dao
abstract class ListsDao {
    @Query(
        """
        SELECT l.id AS id, l.name AS name,
               (SELECT COUNT(*) FROM items i
                 WHERE i.list_id = l.id AND i.done = 0 AND i.deleted_at IS NULL) AS openCount
          FROM lists l
         WHERE l.deleted_at IS NULL
         ORDER BY l.created_at, l.id
        """,
    )
    abstract fun listSummaries(): Flow<List<ListSummary>>

    @Query("SELECT * FROM items WHERE list_id = :listId AND deleted_at IS NULL ORDER BY position, id")
    abstract fun liveItems(listId: String): Flow<List<ItemEntity>>

    @Query("SELECT * FROM items WHERE id = :id")
    abstract suspend fun item(id: String): ItemEntity?

    @Query("SELECT MAX(position) FROM items WHERE list_id = :listId")
    protected abstract suspend fun maxPosition(listId: String): Double?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    protected abstract suspend fun insert(item: ItemEntity)

    @Query(
        """
        UPDATE items SET done = :done, updated_at = :now, dirty = 1, local_version = local_version + 1
         WHERE id = :id AND deleted_at IS NULL
        """,
    )
    abstract suspend fun setDone(id: String, done: Boolean, now: Long): Int

    @Query(
        """
        UPDATE items SET deleted_at = :now, updated_at = :now, dirty = 1, local_version = local_version + 1
         WHERE id = :id AND deleted_at IS NULL
        """,
    )
    abstract suspend fun markDeleted(id: String, now: Long): Int

    /** Inserts a new dirty item after the list's last item (the phone owns positions it creates). */
    @Transaction
    open suspend fun insertAtEnd(
        id: String,
        listId: String,
        text: String,
        now: Long,
    ): ItemEntity {
        val item = ItemEntity(
            id = id,
            listId = listId,
            text = text,
            done = false,
            dueDate = null,
            notes = null,
            position = (maxPosition(listId) ?: 0.0) + 1.0,
            rev = 0,
            createdAt = now,
            updatedAt = now,
            deletedAt = null,
            dirty = true,
            localVersion = 1,
        )
        insert(item)
        return item
    }
}

/**
 * The phone's cache of the server's data (named for M2's lists; M3 adds people, gift ideas,
 * facts and the extraction queue; M4 adds reminders). Never destructively migrated: Dan's lists live here.
 */
@Database(
    entities = [
        ListEntity::class,
        ItemEntity::class,
        PersonEntity::class,
        GiftIdeaEntity::class,
        FactEntity::class,
        PendingExtractionEntity::class,
        ReminderEntity::class,
        NotifiedEntity::class,
        BirthdaySnoozeEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class ListsDatabase : RoomDatabase() {
    abstract fun listsDao(): ListsDao

    abstract fun peopleDao(): PeopleDao

    abstract fun factsDao(): FactsDao

    abstract fun pendingExtractionDao(): PendingExtractionDao

    abstract fun reminderDao(): ReminderDao

    abstract fun syncDao(): SyncDao

    companion object {
        const val NAME = "alfred.db"
    }
}

/**
 * v1 (M2: lists, items) to v2 (M3): adds the people, gift idea, fact and pending extraction
 * tables. The SQL is Room's own `createSql` from `schemas/.../2.json`, so the tables match
 * the entities exactly. Existing tables are untouched.
 */
val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_1_2_SQL.forEach(db::execSQL)
    }
}

private val MIGRATION_1_2_SQL = listOf(
    "CREATE TABLE IF NOT EXISTS `people` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `nicknames` TEXT NOT NULL, " +
        "`relationship` TEXT, `birthday_month` INTEGER, `birthday_day` INTEGER, `birthday_year` INTEGER, `notes` TEXT, " +
        "`rev` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `deleted_at` INTEGER, " +
        "`merged_into` TEXT, `dirty` INTEGER NOT NULL, `local_version` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    "CREATE TABLE IF NOT EXISTS `gift_ideas` (`id` TEXT NOT NULL, `person_id` TEXT NOT NULL, `idea` TEXT NOT NULL, " +
        "`notes` TEXT, `bought` INTEGER NOT NULL, `rev` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, " +
        "`updated_at` INTEGER NOT NULL, `deleted_at` INTEGER, `dirty` INTEGER NOT NULL, `local_version` INTEGER NOT NULL, " +
        "PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_gift_ideas_person_id` ON `gift_ideas` (`person_id`)",
    "CREATE TABLE IF NOT EXISTS `facts` (`id` TEXT NOT NULL, `key` TEXT NOT NULL, `value` TEXT NOT NULL, " +
        "`person_id` TEXT, `source` TEXT NOT NULL, `pinned` INTEGER NOT NULL, `rev` INTEGER NOT NULL, " +
        "`created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `deleted_at` INTEGER, `merged_into` TEXT, " +
        "`dirty` INTEGER NOT NULL, `local_version` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_facts_key` ON `facts` (`key`)",
    "CREATE INDEX IF NOT EXISTS `index_facts_person_id` ON `facts` (`person_id`)",
    "CREATE TABLE IF NOT EXISTS `pending_extractions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
        "`transcript` TEXT NOT NULL, `attempts` INTEGER NOT NULL, `created_at` INTEGER NOT NULL)",
)

/**
 * v2 (M3) to v3 (M4): adds the reminder, notified and birthday snooze tables. The SQL is
 * Room's own `createSql` from `schemas/.../3.json`. Existing tables are untouched.
 */
val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_2_3_SQL.forEach(db::execSQL)
    }
}

private val MIGRATION_2_3_SQL = listOf(
    "CREATE TABLE IF NOT EXISTS `reminders` (`id` TEXT NOT NULL, `text` TEXT NOT NULL, `anchor_local` TEXT NOT NULL, " +
        "`due_local` TEXT NOT NULL, `due_at` INTEGER NOT NULL, `repeat` TEXT NOT NULL, `person_id` TEXT, " +
        "`snoozed_until` INTEGER, `done_at` INTEGER, `rev` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, " +
        "`updated_at` INTEGER NOT NULL, `deleted_at` INTEGER, `dirty` INTEGER NOT NULL, `local_version` INTEGER NOT NULL, " +
        "PRIMARY KEY(`id`))",
    "CREATE TABLE IF NOT EXISTS `reminder_notified` (`key` TEXT NOT NULL, `fired_at` INTEGER NOT NULL, PRIMARY KEY(`key`))",
    "CREATE TABLE IF NOT EXISTS `birthday_snooze` (`key` TEXT NOT NULL, `until` INTEGER NOT NULL, PRIMARY KEY(`key`))",
)
