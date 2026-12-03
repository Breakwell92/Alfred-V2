package co.dbdigital.alfred.lists

import android.util.Log
import co.dbdigital.alfred.data.SettingsRepository
import co.dbdigital.alfred.reminders.ReminderEntity
import kotlinx.coroutines.CancellationException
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
 * The one sync for every cached entity (lists, items, people, gift ideas, facts, reminders). Each push
 * carries the dirty rows of every table and pulls everything changed since the last `rev`
 * the phone applied; [SyncDao.applySyncResult] merges the response. Repositories write dirty
 * rows and call [requestSync].
 */
class SyncEngine(
    private val dao: SyncDao,
    private val api: SyncApi,
    private val settings: SettingsRepository,
    private val syncState: SyncStateStore,
    private val scheduler: SyncScheduler,
    /** Runs after every successful sync (the app re-plans reminder alarms from the fresh rows). */
    private val onSynced: suspend () -> Unit = {},
) {
    private val syncLock = Mutex()
    private val _lastSyncFailed = MutableStateFlow(false)

    /** True when the most recent sync attempt failed (offline, rejected or unauthorised). */
    val lastSyncFailed: StateFlow<Boolean> = _lastSyncFailed.asStateFlow()

    private val _lastSyncResult = MutableStateFlow<SyncResult?>(null)

    /** The outcome of the most recent sync attempt; null before the first one. */
    val lastSyncResult: StateFlow<SyncResult?> = _lastSyncResult.asStateFlow()

    /** Enqueues a background sync, unless no server is configured. */
    suspend fun requestSync() {
        if (serverConfig() != null) scheduler.enqueue()
    }

    /** Pushes dirty rows and pulls changes; one sync runs at a time. */
    suspend fun sync(): SyncResult {
        val result = syncLocked()
        if (result == SyncResult.Ok) {
            try {
                onSynced()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "After-sync hook failed", e)
            }
        }
        return result
    }

    private suspend fun syncLocked(): SyncResult = syncLock.withLock {
        val (url, token) = serverConfig() ?: run {
            _lastSyncFailed.value = false
            _lastSyncResult.value = SyncResult.NotConfigured
            return@withLock SyncResult.NotConfigured
        }
        val result = try {
            // Rows edited while a push was in flight stay dirty; push them again straight
            // away (bounded) rather than waiting for the follow-up job.
            // Against an M2 server people and facts stay dirty by design, so don't re-push.
            var round = 0
            do {
                val fullResponse = pushOnce(url, token)
                round++
            } while (fullResponse && round < MAX_ROUNDS && dao.hasDirtyRows())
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

    /** One push and apply; true when the server answered for every entity (an M3 server). */
    private suspend fun pushOnce(url: String, token: String): Boolean {
        val since = syncState.since()
        val dirty = dao.dirtyRows()
        val batch = PushBatch(
            since = since,
            items = dirty.items.map { it.toWire() },
            people = dirty.people.map { it.toWire() },
            giftIdeas = dirty.giftIdeas.map { it.toWire() },
            facts = dirty.facts.map { it.toWire() },
            reminders = dirty.reminders.map { it.toWire() },
        )
        val response = api.push(url, token, batch)
        // A 2xx confirms every pushed row (applied, unchanged, merged or deliberately ignored),
        // but only for entity types the server answered for: an M2 server drops people, gift
        // ideas, facts and reminders without storing them, and they must stay dirty until an M3 server.
        dao.applySyncResult(
            pushed = dirty.copy(
                people = if (response.people != null) dirty.people else emptyList(),
                giftIdeas = if (response.giftIdeas != null) dirty.giftIdeas else emptyList(),
                facts = if (response.facts != null) dirty.facts else emptyList(),
                reminders = if (response.reminders != null) dirty.reminders else emptyList(),
            ),
            incoming = IncomingRows(
                lists = response.lists.map { it.toEntity() },
                items = response.items.map { it.toEntity() },
                people = response.people.orEmpty().map { it.toEntity() },
                giftIdeas = response.giftIdeas.orEmpty().map { it.toEntity() },
                facts = response.facts.orEmpty().map { it.toEntity() },
                reminders = response.reminders.orEmpty().map { it.toEntity() },
            ),
        )
        syncState.setSince(response.rev)
        return response.people != null && response.giftIdeas != null && response.facts != null && response.reminders != null
    }

    private suspend fun serverConfig(): Pair<String, String>? {
        val s = settings.current()
        val url = s.serverUrl?.takeIf { it.isNotBlank() } ?: return null
        val token = s.serverToken?.takeIf { it.isNotBlank() } ?: return null
        return url to token
    }

    private companion object {
        const val TAG = "Alfred/Sync"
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

internal fun PersonEntity.toWire() = SyncPerson(
    id = id,
    name = name,
    nicknames = nicknames,
    relationship = relationship,
    birthdayMonth = birthdayMonth,
    birthdayDay = birthdayDay,
    birthdayYear = birthdayYear,
    notes = notes,
    rev = rev,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
    mergedInto = mergedInto,
)

internal fun SyncPerson.toEntity() = PersonEntity(
    id = id,
    name = name,
    nicknames = nicknames,
    relationship = relationship,
    birthdayMonth = birthdayMonth,
    birthdayDay = birthdayDay,
    birthdayYear = birthdayYear,
    notes = notes,
    rev = rev,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
    mergedInto = mergedInto,
    dirty = false,
)

internal fun GiftIdeaEntity.toWire() = SyncGiftIdea(
    id = id,
    personId = personId,
    idea = idea,
    notes = notes,
    bought = bought,
    rev = rev,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
)

internal fun SyncGiftIdea.toEntity() = GiftIdeaEntity(
    id = id,
    personId = personId,
    idea = idea,
    notes = notes,
    bought = bought,
    rev = rev,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
    dirty = false,
)

internal fun FactEntity.toWire() = SyncFact(
    id = id,
    key = key,
    value = value,
    personId = personId,
    source = source,
    pinned = pinned,
    rev = rev,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
    mergedInto = mergedInto,
)

internal fun SyncFact.toEntity() = FactEntity(
    id = id,
    key = key,
    value = value,
    personId = personId,
    source = source,
    pinned = pinned,
    rev = rev,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
    mergedInto = mergedInto,
    dirty = false,
)

internal fun ReminderEntity.toWire() = SyncReminder(
    id = id,
    text = text,
    anchorLocal = anchorLocal,
    dueLocal = dueLocal,
    dueAt = dueAt,
    repeat = repeat,
    personId = personId,
    snoozedUntil = snoozedUntil,
    doneAt = doneAt,
    rev = rev,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
)

internal fun SyncReminder.toEntity() = ReminderEntity(
    id = id,
    text = text,
    anchorLocal = anchorLocal,
    dueLocal = dueLocal,
    dueAt = dueAt,
    repeat = repeat,
    personId = personId,
    snoozedUntil = snoozedUntil,
    doneAt = doneAt,
    rev = rev,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
    dirty = false,
)
