package co.dbdigital.alfred.lists

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Lists and items for the app's lists screen. Room is the source of truth for the screen;
 * the Alfred server is the source of truth for the data. Local edits are written to Room
 * as dirty rows and pushed by [SyncEngine.sync], which syncs every entity at once.
 */
class ListsRepository(
    private val dao: ListsDao,
    private val engine: SyncEngine,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** True when the most recent sync attempt failed (offline, rejected or unauthorised). */
    val lastSyncFailed: StateFlow<Boolean> get() = engine.lastSyncFailed

    /** The outcome of the most recent sync attempt; null before the first one. */
    val lastSyncResult: StateFlow<SyncResult?> get() = engine.lastSyncResult

    fun lists(): Flow<List<ListSummary>> = dao.listSummaries()

    fun items(listId: String): Flow<List<ItemEntity>> = dao.liveItems(listId)

    suspend fun addItem(listId: String, text: String) {
        val trimmed = text.trim()
        require(trimmed.isNotEmpty()) { "Item text must not be blank" }
        val now = clock()
        dao.insertAtEnd(uuidV7(now), listId, trimmed, now)
        requestSync()
    }

    suspend fun setDone(itemId: String, done: Boolean) {
        if (dao.setDone(itemId, done, clock()) > 0) requestSync()
    }

    /** Tombstones the item locally (the server sets the real `deleted_at` when it applies the push). */
    suspend fun deleteItem(itemId: String) {
        if (dao.markDeleted(itemId, clock()) > 0) requestSync()
    }

    /** Enqueues a background sync, unless no server is configured. */
    suspend fun requestSync() = engine.requestSync()

    /** Pushes dirty rows of every entity and pulls changes; one sync runs at a time. */
    suspend fun sync(): SyncResult = engine.sync()
}
