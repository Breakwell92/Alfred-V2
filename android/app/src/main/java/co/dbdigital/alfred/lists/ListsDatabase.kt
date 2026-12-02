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
import androidx.room.Upsert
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

/** A dirty row as read at the start of a push: its id and the edit it carried. */
data class PushedVersion(val id: String, val localVersion: Long)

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

    @Query("SELECT * FROM items WHERE dirty = 1")
    abstract suspend fun dirtyItems(): List<ItemEntity>

    @Query("SELECT * FROM items WHERE id = :id")
    abstract suspend fun item(id: String): ItemEntity?

    @Query("SELECT MAX(position) FROM items WHERE list_id = :listId")
    protected abstract suspend fun maxPosition(listId: String): Double?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    protected abstract suspend fun insert(item: ItemEntity)

    @Upsert protected abstract suspend fun upsertList(list: ListEntity)

    @Upsert protected abstract suspend fun upsertItem(item: ItemEntity)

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

    @Query("UPDATE items SET dirty = 0 WHERE id = :id AND local_version = :localVersion")
    protected abstract suspend fun clearDirty(id: String, localVersion: Long)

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

    /**
     * Applies a successful push: every pushed row is confirmed (dirty cleared) unless it was
     * edited again after the push started, then the response rows replace local rows that
     * are not dirty. An incoming tombstone replaces even a dirty row (and so clears dirty).
     */
    @Transaction
    open suspend fun applySyncResult(
        pushed: List<PushedVersion>,
        lists: List<ListEntity>,
        items: List<ItemEntity>,
    ) {
        pushed.forEach { clearDirty(it.id, it.localVersion) }
        lists.forEach { upsertList(it) }
        items.forEach { incoming ->
            val local = item(incoming.id)
            when {
                local == null -> upsertItem(incoming)
                !local.dirty -> upsertItem(incoming.copy(localVersion = local.localVersion))
                // A server tombstone always wins: the server ignores later pushes to a deleted
                // item and won't send the tombstone again once `since` moves past it.
                incoming.deletedAt != null -> upsertItem(incoming.copy(localVersion = local.localVersion))
            }
        }
    }
}

@Database(entities = [ListEntity::class, ItemEntity::class], version = 1, exportSchema = true)
abstract class ListsDatabase : RoomDatabase() {
    abstract fun listsDao(): ListsDao

    companion object {
        const val NAME = "alfred.db"
    }
}
