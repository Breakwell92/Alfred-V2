package co.dbdigital.alfred.ui.lists

import android.app.Application
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import co.dbdigital.alfred.data.FakeKeyCipher
import co.dbdigital.alfred.data.SettingsRepository
import co.dbdigital.alfred.lists.FakeSyncApi
import co.dbdigital.alfred.lists.ListsDatabase
import co.dbdigital.alfred.lists.ListsRepository
import co.dbdigital.alfred.lists.SyncAuthException
import co.dbdigital.alfred.lists.SyncEngine
import co.dbdigital.alfred.lists.SyncItem
import co.dbdigital.alfred.lists.SyncList
import co.dbdigital.alfred.lists.SyncResponse
import co.dbdigital.alfred.lists.SyncScheduler
import co.dbdigital.alfred.lists.SyncStateStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ListsViewModelTest {
    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var db: ListsDatabase
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var settings: SettingsRepository
    private val api = FakeSyncApi()
    private lateinit var repo: ListsRepository

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ListsDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dataStore = PreferenceDataStoreFactory.create(scope = scope) { File(tmp.newFolder(), "settings.preferences_pb") }
        settings = SettingsRepository(dataStore, FakeKeyCipher())
        repo = ListsRepository(db.listsDao(), SyncEngine(db.syncDao(), api, settings, SyncStateStore(dataStore), SyncScheduler { }))
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
        db.close()
        scope.cancel()
    }

    private fun <T> await(block: suspend () -> T): T = runBlocking { withTimeout(5_000) { block() } }

    private fun configure() = await { settings.setServer("https://mac.example.ts.net", "secret-token") }

    private fun serverItem(id: String, text: String, rev: Long, done: Boolean = false) =
        SyncItem(id, "L1", text, done, null, null, rev.toDouble(), rev, 10, 10 + rev, null)

    private fun seedShopping() {
        api.handler = {
            SyncResponse(
                3,
                listOf(SyncList("L1", "Shopping", 1, 10, 10, null)),
                listOf(serverItem("I1", "milk", 2), serverItem("I2", "eggs", 3)),
            )
        }
        await { repo.sync() }
    }

    @Test fun overviewShowsNotConfiguredMessage() {
        val vm = ListsViewModel(repo, settings)

        val state = await { vm.state.first { it.loaded } }

        assertFalse(state.configured)
        assertEquals(emptyList<Any>(), state.lists)
        assertFalse(state.offline)
    }

    @Test fun overviewShowsOfflineWhenLastSyncFailed() {
        configure()
        api.failWith = IOException("no route")

        val vm = ListsViewModel(repo, settings)

        val state = await { vm.state.first { it.loaded && it.offline } }
        assertEquals(true, state.configured)
    }

    @Test fun overviewShowsTokenRejectedOnAuthFailure() {
        configure()
        api.failWith = SyncAuthException()

        val vm = ListsViewModel(repo, settings)

        val state = await { vm.state.first { it.loaded && it.tokenRejected } }
        assertFalse(state.offline)
    }

    private val shoppingResponse = SyncResponse(
        3,
        listOf(SyncList("L1", "Shopping", 1, 10, 10, null)),
        listOf(serverItem("I1", "milk", 2), serverItem("I2", "eggs", 3)),
    )

    @Test fun refreshAfterConfiguringShowsLists() {
        val vm = ListsViewModel(repo, settings)
        assertFalse(await { vm.state.first { it.loaded } }.configured)

        configure()
        api.handler = { shoppingResponse }
        vm.refresh()

        val state = await { vm.state.first { it.configured && it.lists.isNotEmpty() } }
        assertEquals(listOf("Shopping"), state.lists.map { it.name })
        assertFalse(state.offline)
        assertFalse(state.tokenRejected)
    }

    @Test fun refreshAfterFixingTokenClearsTokenRejected() {
        configure()
        api.failWith = SyncAuthException()
        val vm = ListsViewModel(repo, settings)
        await { vm.state.first { it.loaded && it.tokenRejected } }

        api.failWith = null
        api.handler = { shoppingResponse }
        await { settings.setServer("https://mac.example.ts.net", "fixed-token") }
        vm.refresh()

        val state = await { vm.state.first { !it.tokenRejected && it.lists.isNotEmpty() } }
        assertFalse(state.offline)
    }

    @Test fun overlappingRefreshesRunOneSync() {
        configure()
        val gate = CompletableDeferred<Unit>()
        api.handler = { gate.await(); shoppingResponse }
        val vm = ListsViewModel(repo, settings) // init starts a sync that blocks on the gate
        await { while (api.calls.isEmpty()) delay(10) }

        vm.refresh()
        vm.refresh()
        gate.complete(Unit)

        await { vm.state.first { it.lists.isNotEmpty() } }
        await { delay(200) }
        assertEquals(1, api.calls.size)
    }

    @Test fun tickCallsSetDone() {
        configure()
        seedShopping()
        val vm = ListDetailViewModel(SavedStateHandle(mapOf("id" to "L1")), repo)

        vm.setDone("I1", true)

        val items = await { repo.items("L1").first { list -> list.first { it.id == "I1" }.done } }
        assertEquals(listOf(true, false), items.map { it.done })
        val shown = await { vm.state.first { it.loaded } }
        assertEquals(listOf("eggs", "milk"), shown.items.map { it.text })
    }

    @Test fun addIgnoresBlankText() {
        configure()
        seedShopping()
        val vm = ListDetailViewModel(SavedStateHandle(mapOf("id" to "L1")), repo)

        vm.addItem("   ")
        vm.addItem(" bread ")

        val items = await { repo.items("L1").first { it.size == 3 } }
        assertEquals(listOf("milk", "eggs", "bread"), items.map { it.text })
    }
}
