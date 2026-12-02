package co.dbdigital.alfred.lists

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import co.dbdigital.alfred.data.FakeKeyCipher
import co.dbdigital.alfred.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.rules.TemporaryFolder
import java.io.Closeable
import java.io.File

/**
 * An in-memory database, settings with a configured server, a [FakeSyncApi] and a
 * [SyncEngine] over them, for repository tests under Robolectric.
 */
class SyncTestEnv(tmp: TemporaryFolder) : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val db: ListsDatabase = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ListsDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val dataStore: DataStore<Preferences> =
        PreferenceDataStoreFactory.create(scope = scope) { File(tmp.newFolder(), "settings.preferences_pb") }
    val settings = SettingsRepository(dataStore, FakeKeyCipher())
    val syncState = SyncStateStore(dataStore)
    val api = FakeSyncApi()
    var enqueued = 0
    var now = 1_000L
    val engine = SyncEngine(db.syncDao(), api, settings, syncState, SyncScheduler { enqueued++ })

    init {
        runBlocking { settings.setServer("https://mac.example.ts.net", "secret-token") }
    }

    /** Runs one sync whose response is [response] (the same for every round). */
    suspend fun syncWith(response: SyncResponse): SyncResult {
        api.handler = { response }
        return engine.sync()
    }

    override fun close() {
        db.close()
        scope.cancel()
    }
}

fun serverPerson(
    id: String,
    name: String,
    rev: Long,
    relationship: String? = null,
    deletedAt: Long? = null,
    mergedInto: String? = null,
) = SyncPerson(
    id = id, name = name, relationship = relationship, rev = rev, createdAt = 10, updatedAt = 10 + rev,
    deletedAt = deletedAt, mergedInto = mergedInto,
)

fun serverGift(id: String, personId: String, idea: String, rev: Long, deletedAt: Long? = null) =
    SyncGiftIdea(id = id, personId = personId, idea = idea, rev = rev, createdAt = 10, updatedAt = 10 + rev, deletedAt = deletedAt)

fun serverFact(
    id: String,
    key: String,
    value: String,
    rev: Long,
    personId: String? = null,
    source: String = "said",
    pinned: Boolean = false,
    deletedAt: Long? = null,
    mergedInto: String? = null,
) = SyncFact(
    id = id, key = key, value = value, personId = personId, source = source, pinned = pinned, rev = rev,
    createdAt = 10, updatedAt = 10 + rev, deletedAt = deletedAt, mergedInto = mergedInto,
)

fun serverReminder(
    id: String,
    text: String,
    rev: Long,
    dueLocal: String = "2026-12-25T09:00",
    dueAt: Long = 1_000_000L,
    repeat: String = "none",
    personId: String? = null,
    snoozedUntil: Long? = null,
    doneAt: Long? = null,
    deletedAt: Long? = null,
) = SyncReminder(
    id = id, text = text, anchorLocal = dueLocal, dueLocal = dueLocal, dueAt = dueAt, repeat = repeat,
    personId = personId, snoozedUntil = snoozedUntil, doneAt = doneAt, rev = rev, createdAt = 10,
    updatedAt = 10 + rev, deletedAt = deletedAt,
)
