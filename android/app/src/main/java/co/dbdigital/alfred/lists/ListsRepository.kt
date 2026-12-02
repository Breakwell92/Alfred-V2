package co.dbdigital.alfred.lists

import android.util.Log
import co.dbdigital.alfred.data.SettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

enum class SyncResult { Ok, Offline, NotConfigured, AuthFailed }

/** Schedules a background sync (WorkManager in the app). */
fun interface SyncScheduler {
    fun enqueue()
}

/**
 * Lists and items for the app's lists screen. Room is the source of truth for the screen;
 * the Alfred server is the source of truth for the data. Local edits are written to Room
 * as dirty rows and pushed by [sync], which also pulls everything changed since the last
 * `rev` the phone applied.
 */
class ListsRepository(
    private val dao: ListsDao,
    private val api: SyncApi,
    private val settings: SettingsRepository,
    private val syncState: SyncStateStore,
    private val scheduler: SyncScheduler,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val syncLock = Mutex()
    private val _lastSyncFailed = MutableStateFlow(false)

    /** True when the most recent sync attempt failed (offline, rejected or unauthorised). */
    val lastSyncFailed: StateFlow<Boolean> = _lastSyncFailed.asStateFlow()

    private val _lastSyncResult = MutableStateFlow<SyncResult?>(null)

    /** The outcome of the most recent sync attempt; null before the first one. */
    val lastSyncResult: StateFlow<SyncResult?> = _lastSyncResult.asStateFlow()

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
    suspend fun requestSync() {
        if (serverConfig() != null) scheduler.enqueue()
    }

    /** Pushes dirty rows and pulls changes; one sync runs at a time. */
    suspend fun sync(): SyncResult = syncLock.withLock {
        val (url, token) = serverConfig() ?: run {
            _lastSyncFailed.value = false
            _lastSyncResult.value = SyncResult.NotConfigured
            return@withLock SyncResult.NotConfigured
        }
        val result = try {
            // Rows edited while a push was in flight stay dirty; push them again straight
            // away (bounded) rather than waiting for the follow-up job.
            var round = 0
            do {
                pushOnce(url, token)
                round++
            } while (round < MAX_ROUNDS && dao.dirtyItems().isNotEmpty())
            SyncResult.Ok
        } catch (e: SyncAuthException) {
            Log.w(TAG, "Sync unauthorised: check the server token")
            SyncResult.AuthFailed
        } catch (e: SyncRejectedException) {
            Log.e(TAG, "Server rejected the push; rows stay dirty: ${e.message}")
            SyncResult.Offline
        } catch (e: IOException) {
            Log.i(TAG, "Sync failed (${e.javaClass.simpleName}): ${e.message}")
            SyncResult.Offline
        }
        _lastSyncFailed.value = result != SyncResult.Ok
        _lastSyncResult.value = result
        result
    }

    private suspend fun pushOnce(url: String, token: String) {
        val since = syncState.since()
        val dirty = dao.dirtyItems()
        val response = api.push(url, token, since, dirty.map { it.toWire() })
        // A 2xx confirms every pushed row: applied, unchanged or deliberately ignored.
        dao.applySyncResult(
            pushed = dirty.map { PushedVersion(it.id, it.localVersion) },
            lists = response.lists.map { it.toEntity() },
            items = response.items.map { it.toEntity() },
        )
        syncState.setSince(response.rev)
    }

    private suspend fun serverConfig(): Pair<String, String>? {
        val s = settings.current()
        val url = s.serverUrl?.takeIf { it.isNotBlank() } ?: return null
        val token = s.serverToken?.takeIf { it.isNotBlank() } ?: return null
        return url to token
    }

    private companion object {
        const val TAG = "Alfred/Lists"
        const val MAX_ROUNDS = 3
    }
}

internal fun ItemEntity.toWire() = SyncItem(
    id = id,
    listId = listId,
    text = text,
    done = done,
    dueDate = dueDate,
    notes = notes,
    position = position,
    rev = rev,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
)

internal fun SyncItem.toEntity() = ItemEntity(
    id = id,
    listId = listId,
    text = text,
    done = done,
    dueDate = dueDate,
    notes = notes,
    position = position,
    rev = rev,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
    dirty = false,
)

internal fun SyncList.toEntity() = ListEntity(id, name, rev, createdAt, updatedAt, deletedAt)
