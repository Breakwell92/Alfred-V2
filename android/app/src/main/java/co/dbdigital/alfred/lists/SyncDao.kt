package co.dbdigital.alfred.lists

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import co.dbdigital.alfred.reminders.ReminderEntity

/** The dirty rows of every synced table, read together at the start of a push. */
data class DirtyRows(
    val items: List<ItemEntity>,
    val people: List<PersonEntity>,
    val giftIdeas: List<GiftIdeaEntity>,
    val facts: List<FactEntity>,
    val reminders: List<ReminderEntity>,
)

/** The rows of a sync response, converted to entities (not dirty). */
data class IncomingRows(
    val lists: List<ListEntity> = emptyList(),
    val items: List<ItemEntity> = emptyList(),
    val people: List<PersonEntity> = emptyList(),
    val giftIdeas: List<GiftIdeaEntity> = emptyList(),
    val facts: List<FactEntity> = emptyList(),
    val reminders: List<ReminderEntity> = emptyList(),
)

/**
 * The sync bookkeeping for every table. The rules are M2's, for every entity:
 * - a 2xx confirms every pushed row (dirty cleared) unless it was edited again after the
 *   push started;
 * - an incoming row replaces a local row that isn't dirty;
 * - an incoming tombstone always wins, even over a dirty row (the server ignores later
 *   pushes to it and won't send it again once `since` moves past it).
 *
 * People are applied before gift ideas and facts, and within each table live rows before
 * tombstones, so a merge tombstone's canonical row is already in place when it lands.
 */
@Dao
abstract class SyncDao {
    @Query("SELECT * FROM items WHERE dirty = 1")
    abstract suspend fun dirtyItems(): List<ItemEntity>

    /**
     * Tombstones first, then by local_version (a per-row edit count, so just a stable order):
     * the server applies rows in order, so a delete
     * must land before a new row re-using the same key (or name), or the new row folds into
     * the old one and the delete removes both.
     */
    @Query("SELECT * FROM people WHERE dirty = 1 ORDER BY deleted_at IS NULL, local_version, id")
    protected abstract suspend fun dirtyPeople(): List<PersonEntity>

    @Query("SELECT * FROM gift_ideas WHERE dirty = 1")
    protected abstract suspend fun dirtyGiftIdeas(): List<GiftIdeaEntity>

    /** Tombstones first, then by local_version (see [dirtyPeople]). */
    @Query("SELECT * FROM facts WHERE dirty = 1 ORDER BY deleted_at IS NULL, local_version, id")
    protected abstract suspend fun dirtyFacts(): List<FactEntity>

    /** Tombstones first, then by local_version (see [dirtyPeople]). */
    @Query("SELECT * FROM reminders WHERE dirty = 1 ORDER BY deleted_at IS NULL, local_version, id")
    protected abstract suspend fun dirtyReminders(): List<ReminderEntity>

    @Transaction
    open suspend fun dirtyRows(): DirtyRows = DirtyRows(dirtyItems(), dirtyPeople(), dirtyGiftIdeas(), dirtyFacts(), dirtyReminders())

    @Query(
        """
        SELECT EXISTS(SELECT 1 FROM items WHERE dirty = 1) OR EXISTS(SELECT 1 FROM people WHERE dirty = 1)
            OR EXISTS(SELECT 1 FROM gift_ideas WHERE dirty = 1) OR EXISTS(SELECT 1 FROM facts WHERE dirty = 1)
            OR EXISTS(SELECT 1 FROM reminders WHERE dirty = 1)
        """,
    )
    abstract suspend fun hasDirtyRows(): Boolean

    @Query("SELECT * FROM items WHERE id = :id") protected abstract suspend fun item(id: String): ItemEntity?

    @Query("SELECT * FROM people WHERE id = :id") protected abstract suspend fun person(id: String): PersonEntity?

    @Query("SELECT * FROM gift_ideas WHERE id = :id") protected abstract suspend fun giftIdea(id: String): GiftIdeaEntity?

    @Query("SELECT * FROM facts WHERE id = :id") protected abstract suspend fun fact(id: String): FactEntity?

    @Query("SELECT * FROM reminders WHERE id = :id") protected abstract suspend fun reminder(id: String): ReminderEntity?

    @Upsert protected abstract suspend fun upsertList(list: ListEntity)

    @Upsert protected abstract suspend fun upsertItem(item: ItemEntity)

    @Upsert protected abstract suspend fun upsertPerson(person: PersonEntity)

    @Upsert protected abstract suspend fun upsertGiftIdea(gift: GiftIdeaEntity)

    @Upsert protected abstract suspend fun upsertFact(fact: FactEntity)

    @Upsert protected abstract suspend fun upsertReminder(reminder: ReminderEntity)

    @Query("UPDATE items SET dirty = 0 WHERE id = :id AND local_version = :localVersion")
    protected abstract suspend fun clearItemDirty(id: String, localVersion: Long)

    @Query("UPDATE people SET dirty = 0 WHERE id = :id AND local_version = :localVersion")
    protected abstract suspend fun clearPersonDirty(id: String, localVersion: Long)

    @Query("UPDATE gift_ideas SET dirty = 0 WHERE id = :id AND local_version = :localVersion")
    protected abstract suspend fun clearGiftIdeaDirty(id: String, localVersion: Long)

    @Query("UPDATE facts SET dirty = 0 WHERE id = :id AND local_version = :localVersion")
    protected abstract suspend fun clearFactDirty(id: String, localVersion: Long)

    @Query("UPDATE reminders SET dirty = 0 WHERE id = :id AND local_version = :localVersion")
    protected abstract suspend fun clearReminderDirty(id: String, localVersion: Long)

    /** A merge: rows pointing at the merged person now point at the survivor (dirty flags kept). */
    @Query("UPDATE gift_ideas SET person_id = :to WHERE person_id = :from")
    protected abstract suspend fun repointGiftIdeas(from: String, to: String)

    @Query("UPDATE facts SET person_id = :to WHERE person_id = :from")
    protected abstract suspend fun repointFacts(from: String, to: String)

    /** The server's person-delete cascade, mirrored locally; the server already did it, so not dirty. */
    @Query(
        """
        UPDATE gift_ideas SET deleted_at = :deletedAt, updated_at = :deletedAt, dirty = 0
         WHERE person_id = :personId AND deleted_at IS NULL
        """,
    )
    protected abstract suspend fun tombstoneGiftIdeasOf(personId: String, deletedAt: Long)

    @Query("UPDATE facts SET person_id = NULL WHERE person_id = :personId")
    protected abstract suspend fun unlinkFactsOf(personId: String)

    /** Applies a successful push's confirmation and the response rows, in one transaction. */
    @Transaction
    open suspend fun applySyncResult(pushed: DirtyRows, incoming: IncomingRows) {
        pushed.items.forEach { clearItemDirty(it.id, it.localVersion) }
        pushed.people.forEach { clearPersonDirty(it.id, it.localVersion) }
        pushed.giftIdeas.forEach { clearGiftIdeaDirty(it.id, it.localVersion) }
        pushed.facts.forEach { clearFactDirty(it.id, it.localVersion) }
        pushed.reminders.forEach { clearReminderDirty(it.id, it.localVersion) }

        incoming.lists.forEach { upsertList(it) }
        incoming.items.forEach { row ->
            val local = item(row.id)
            if (wins(local?.dirty, row.deletedAt)) upsertItem(row.copy(localVersion = local?.localVersion ?: 0))
        }

        incoming.people.liveFirst { it.deletedAt }.forEach { row ->
            val deletedAt = row.deletedAt
            if (deletedAt != null) {
                if (row.mergedInto != null) {
                    repointGiftIdeas(row.id, row.mergedInto)
                    repointFacts(row.id, row.mergedInto)
                } else {
                    tombstoneGiftIdeasOf(row.id, deletedAt)
                    unlinkFactsOf(row.id)
                }
            }
            val local = person(row.id)
            if (wins(local?.dirty, deletedAt)) upsertPerson(row.copy(localVersion = local?.localVersion ?: 0))
        }
        incoming.giftIdeas.liveFirst { it.deletedAt }.forEach { row ->
            val local = giftIdea(row.id)
            if (wins(local?.dirty, row.deletedAt)) upsertGiftIdea(row.copy(localVersion = local?.localVersion ?: 0))
        }
        incoming.facts.liveFirst { it.deletedAt }.forEach { row ->
            val local = fact(row.id)
            if (wins(local?.dirty, row.deletedAt)) upsertFact(row.copy(localVersion = local?.localVersion ?: 0))
        }
        incoming.reminders.liveFirst { it.deletedAt }.forEach { row ->
            val local = reminder(row.id)
            if (wins(local?.dirty, row.deletedAt)) upsertReminder(row.copy(localVersion = local?.localVersion ?: 0))
        }
    }

    /** An incoming row replaces a missing or clean local row; a tombstone replaces any row. */
    private fun wins(localDirty: Boolean?, incomingDeletedAt: Long?) =
        localDirty != true || incomingDeletedAt != null

    private inline fun <T> List<T>.liveFirst(crossinline deletedAt: (T) -> Long?): List<T> =
        sortedBy { deletedAt(it) != null }
}
