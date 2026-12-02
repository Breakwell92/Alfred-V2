package co.dbdigital.alfred.lists

import android.app.Application
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import co.dbdigital.alfred.data.FakeKeyCipher
import co.dbdigital.alfred.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/** A scripted stand-in for the server: each push is answered by [handler], or fails with [failWith]. */
class FakeSyncApi : SyncApi {
    data class Call(val baseUrl: String, val token: String, val batch: PushBatch) {
        val since: Long get() = batch.since
        val items: List<SyncItem> get() = batch.items
    }

    val calls = mutableListOf<Call>()
    var failWith: Exception? = null

    /**
     * False (default): behaves like an M4 server, which always sends every collection (absent
     * ones in [handler]'s response are filled with empty lists). True: an M2-shaped response.
     */
    var m2Server = false
    var handler: suspend (Call) -> SyncResponse = { SyncResponse(it.since, emptyList(), emptyList()) }

    override suspend fun push(baseUrl: String, token: String, batch: PushBatch): SyncResponse {
        val call = Call(baseUrl, token, batch)
        calls += call
        failWith?.let { throw it }
        val response = handler(call)
        return if (m2Server) {
            response.copy(people = null, giftIdeas = null, facts = null, reminders = null)
        } else {
            response.copy(
                people = response.people ?: emptyList(),
                giftIdeas = response.giftIdeas ?: emptyList(),
                facts = response.facts ?: emptyList(),
                reminders = response.reminders ?: emptyList(),
            )
        }
    }
}

/**
 * Repository tests run against a real in-memory Room database under Robolectric, so the
 * DAO's SQL (tombstone filtering, open counts, dirty bookkeeping) is exercised for real.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ListsRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var db: ListsDatabase
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var settings: SettingsRepository
    private lateinit var syncState: SyncStateStore
    private val api = FakeSyncApi()
    private var enqueued = 0
    private var now = 1_000L
    private lateinit var repo: ListsRepository

    private val shopping = SyncList("L1", "Shopping", 1, 10, 10, null)

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ListsDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dataStore = PreferenceDataStoreFactory.create(scope = scope) { File(tmp.newFolder(), "settings.preferences_pb") }
        settings = SettingsRepository(dataStore, FakeKeyCipher())
        syncState = SyncStateStore(dataStore)
        val engine = SyncEngine(db.syncDao(), api, settings, syncState, SyncScheduler { enqueued++ })
        repo = ListsRepository(dao = db.listsDao(), engine = engine, clock = { now })
        runBlocking { settings.setServer("https://mac.example.ts.net", "secret-token") }
    }

    @After fun tearDown() {
        db.close()
        scope.cancel()
    }

    private fun serverItem(id: String, text: String, rev: Long, done: Boolean = false, deletedAt: Long? = null) =
        SyncItem(id, "L1", text, done, null, null, rev.toDouble(), rev, 10, 10 + rev, deletedAt)

    @Test fun firstSyncPullsEverything() = runBlocking {
        api.handler = {
            SyncResponse(3, listOf(shopping), listOf(serverItem("I1", "milk", 2), serverItem("I2", "eggs", 3, done = true)))
        }

        assertEquals(SyncResult.Ok, repo.sync())

        val call = api.calls.single()
        assertEquals(0L, call.since)
        assertEquals("https://mac.example.ts.net", call.baseUrl)
        assertEquals("secret-token", call.token)
        assertTrue(call.items.isEmpty())
        assertEquals(listOf(ListSummary("L1", "Shopping", 1)), repo.lists().first())
        assertEquals(listOf("milk", "eggs"), repo.items("L1").first().map { it.text })
        assertFalse(repo.lastSyncFailed.value)
    }

    @Test fun localAddIsDirtyThenPushedAndCleared() = runBlocking {
        api.handler = { SyncResponse(1, listOf(shopping), emptyList()) }
        repo.sync()
        enqueued = 0

        repo.addItem("L1", "  bread ")

        val added = repo.items("L1").first().single()
        assertEquals("bread", added.text)
        assertTrue(added.dirty)
        assertEquals(1.0, added.position, 0.0)
        assertEquals(7, java.util.UUID.fromString(added.id).version())
        assertEquals(1, enqueued)
        assertEquals(1, repo.lists().first().single().openCount)

        api.handler = { c -> SyncResponse(2, emptyList(), c.items.map { it.copy(rev = 2, updatedAt = 500) }) }
        assertEquals(SyncResult.Ok, repo.sync())

        val pushed = api.calls.last()
        assertEquals(1L, pushed.since)
        assertEquals(listOf(added.id), pushed.items.map { it.id })
        assertEquals("L1", pushed.items.single().listId)
        val after = repo.items("L1").first().single()
        assertFalse(after.dirty)
        assertEquals(2L, after.rev)
        assertEquals(500L, after.updatedAt)
    }

    @Test fun tombstoneFromServerRemovesFromFlow() = runBlocking {
        api.handler = { SyncResponse(2, listOf(shopping), listOf(serverItem("I1", "milk", 2))) }
        repo.sync()
        assertEquals(1, repo.items("L1").first().size)

        api.handler = { SyncResponse(3, emptyList(), listOf(serverItem("I1", "milk", 3, deletedAt = 99))) }
        repo.sync()

        assertTrue(repo.items("L1").first().isEmpty())
        assertEquals(0, repo.lists().first().single().openCount)

        api.handler = { SyncResponse(4, listOf(shopping.copy(rev = 4, deletedAt = 120)), emptyList()) }
        repo.sync()
        assertTrue(repo.lists().first().isEmpty())
    }

    @Test fun dirtyRowsSurviveAndArePushedNextSync() = runBlocking {
        api.handler = { SyncResponse(1, listOf(shopping), emptyList()) }
        repo.sync()

        api.failWith = IOException("no route to host")
        repo.addItem("L1", "bread")
        assertEquals(SyncResult.Offline, repo.sync())
        assertTrue(repo.lastSyncFailed.value)
        assertTrue(repo.items("L1").first().single().dirty)
        assertEquals(1L, syncState.since())

        api.failWith = null
        api.handler = { c -> SyncResponse(2, emptyList(), c.items.map { it.copy(rev = 2) }) }
        assertEquals(SyncResult.Ok, repo.sync())

        assertEquals("bread", api.calls.last().items.single().text)
        assertFalse(repo.items("L1").first().single().dirty)
        assertFalse(repo.lastSyncFailed.value)
    }

    @Test fun authFailureReported() = runBlocking {
        api.failWith = SyncAuthException()

        assertEquals(SyncResult.AuthFailed, repo.sync())
        assertTrue(repo.lastSyncFailed.value)
    }

    @Test fun sinceAdvancesToReturnedRev() = runBlocking {
        api.handler = { SyncResponse(42, listOf(shopping), emptyList()) }
        repo.sync()
        assertEquals(42L, syncState.since())

        api.handler = { SyncResponse(it.since, emptyList(), emptyList()) }
        repo.sync()
        assertEquals(42L, api.calls.last().since)
    }

    @Test fun firstM3SyncIgnoresTheM2Since() = runBlocking {
        // An M2 app may have advanced `since` past people and facts it couldn't parse, so the
        // first M3 sync pulls everything again.
        dataStore.edit { it[longPreferencesKey("lists_since")] = 42L }

        assertEquals(0L, syncState.since())
        repo.sync()
        assertEquals(0L, api.calls.single().since)
    }

    @Test fun notConfiguredSkipsSyncAndDoesNotEnqueue() = runBlocking {
        settings.setServer(null, null)

        assertEquals(SyncResult.NotConfigured, repo.sync())
        assertTrue(api.calls.isEmpty())
        repo.requestSync()
        assertEquals(0, enqueued)
    }

    @Test fun badRequestKeepsRowsDirtyAndReportsFailure() = runBlocking {
        api.handler = { SyncResponse(1, listOf(shopping), emptyList()) }
        repo.sync()
        repo.addItem("L1", "bread")

        api.failWith = SyncRejectedException("invalid item id")
        assertEquals(SyncResult.Offline, repo.sync())

        assertTrue(repo.lastSyncFailed.value)
        assertTrue(repo.items("L1").first().single().dirty)
        assertEquals(1L, syncState.since())
    }

    @Test fun twoXxConfirmsPushedRowsTheServerIgnored() = runBlocking {
        api.handler = { SyncResponse(1, listOf(shopping), emptyList()) }
        repo.sync()
        repo.addItem("L1", "bread")

        // The server ignores the push (e.g. its list was deleted) and returns nothing for it.
        api.handler = { SyncResponse(1, emptyList(), emptyList()) }
        assertEquals(SyncResult.Ok, repo.sync())

        assertFalse(repo.items("L1").first().single().dirty)
        repo.sync()
        assertTrue(api.calls.last().items.isEmpty())
    }

    @Test fun editDuringPushStaysDirtyAndIsNotOverwritten() = runBlocking {
        api.handler = { SyncResponse(2, listOf(shopping), listOf(serverItem("I1", "milk", 2))) }
        repo.sync()
        repo.setDone("I1", true)

        var editedMidPush = false
        api.handler = { c ->
            if (!editedMidPush) {
                editedMidPush = true
                repo.setDone("I1", false)
            }
            SyncResponse(3, emptyList(), c.items.map { it.copy(rev = 3) })
        }
        assertEquals(SyncResult.Ok, repo.sync())

        // The first round pushed done=true; the mid-push edit (done=false) is kept and pushed next.
        assertEquals(listOf(true, false), api.calls.takeLast(2).map { it.items.single().done })
        val item = repo.items("L1").first().single()
        assertFalse(item.done)
        assertFalse(item.dirty)
    }

    @Test fun responseRowDoesNotReplaceDirtyLocalRow() = runBlocking {
        api.handler = { SyncResponse(2, listOf(shopping), listOf(serverItem("I1", "milk", 2))) }
        repo.sync()
        api.failWith = IOException("offline")
        repo.setDone("I1", true)
        repo.sync()

        // A pull that returns the server's (older) copy must not undo the unpushed tick.
        api.failWith = null
        var first = true
        api.handler = { c ->
            if (first) {
                first = false
                repo.setDone("I1", true) // touch again mid-push so the row stays dirty
                SyncResponse(3, emptyList(), listOf(serverItem("I1", "milk", 3, done = false)))
            } else {
                SyncResponse(4, emptyList(), c.items.map { it.copy(rev = 4) })
            }
        }
        repo.sync()

        assertTrue(repo.items("L1").first().single().done)
    }

    @Test fun deleteItemHidesItAndPushesTombstone() = runBlocking {
        api.handler = { SyncResponse(2, listOf(shopping), listOf(serverItem("I1", "milk", 2))) }
        repo.sync()
        now = 5_000

        repo.deleteItem("I1")

        assertTrue(repo.items("L1").first().isEmpty())
        api.handler = { c -> SyncResponse(3, emptyList(), c.items.map { it.copy(rev = 3) }) }
        repo.sync()
        assertEquals(5_000L, api.calls.last().items.single().deletedAt)
    }

    @Test fun addItemPositionsAfterExistingItems() = runBlocking {
        api.handler = { SyncResponse(5, listOf(shopping), listOf(serverItem("I1", "milk", 5))) }
        repo.sync()

        repo.addItem("L1", "bread")

        assertEquals(listOf("milk" to 5.0, "bread" to 6.0), repo.items("L1").first().map { it.text to it.position })
    }

    @Test fun incomingTombstoneWinsOverDirtyLocalRow() = runBlocking {
        api.handler = { SyncResponse(2, listOf(shopping), listOf(serverItem("I1", "milk", 2))) }
        repo.sync()
        repo.setDone("I1", true)

        // The item was deleted on the server; the edit is made again mid-push so the row is
        // still dirty when the tombstone arrives. The tombstone must win, or `since` moves
        // past it and the item lingers forever.
        var first = true
        api.handler = { c ->
            if (first) {
                first = false
                repo.setDone("I1", false)
                SyncResponse(3, emptyList(), listOf(serverItem("I1", "milk", 3, deletedAt = 99)))
            } else {
                // Like the real server: the push to a tombstoned item is ignored and the
                // tombstone (rev 3 <= since) is not sent again.
                SyncResponse(3, emptyList(), emptyList())
            }
        }
        assertEquals(SyncResult.Ok, repo.sync())

        assertTrue(repo.items("L1").first().isEmpty())
        val row = db.listsDao().item("I1")!!
        assertEquals(99L, row.deletedAt)
        assertFalse(row.dirty)
    }
}
