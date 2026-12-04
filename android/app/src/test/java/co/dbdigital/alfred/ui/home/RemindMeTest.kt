package co.dbdigital.alfred.ui.home

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import co.dbdigital.alfred.data.SettingsRepository
import co.dbdigital.alfred.lists.FakeSyncApi
import co.dbdigital.alfred.lists.ListsDatabase
import co.dbdigital.alfred.lists.ListsRepository
import co.dbdigital.alfred.lists.SyncEngine
import co.dbdigital.alfred.lists.SyncScheduler
import co.dbdigital.alfred.lists.SyncStateStore
import co.dbdigital.alfred.remote.FakeMcpClient
import co.dbdigital.alfred.remote.FakePreferencesDataStore
import co.dbdigital.alfred.remote.McpClient
import co.dbdigital.alfred.remote.McpToolSource
import co.dbdigital.alfred.remote.settingsWithServer
import co.dbdigital.alfred.tools.ToolResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RemindMeTest {
    private lateinit var db: ListsDatabase
    private var syncsEnqueued = 0
    private val at = ZonedDateTime.of(2026, 12, 4, 15, 55, 0, 0, ZoneId.of("Europe/London"))

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ListsDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After fun tearDown() = db.close()

    private fun TestScope.remindMe(settings: SettingsRepository, client: () -> McpClient): RemindMe {
        val mcp = McpToolSource({ _, _ -> client() }, settings, backgroundScope)
        val engine = SyncEngine(
            db.syncDao(), FakeSyncApi(), settings, SyncStateStore(FakePreferencesDataStore()),
            SyncScheduler { syncsEnqueued++ },
        )
        return RemindMe(mcp, ListsRepository(db.listsDao(), engine), settings)
    }

    @Test fun sendsAddReminderWithTextAndWhen() = runTest {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val client = FakeMcpClient(call = { name, args -> calls += name to args; ToolResult(listOf("ok")) })
        val ok = remindMe(settingsWithServer()) { client }.create("Design review", at)

        assertTrue(ok)
        assertEquals(1, calls.size)
        val (name, args) = calls.single()
        assertEquals("add_reminder", name)
        assertEquals(setOf("text", "when"), args.keys)
        assertEquals(JsonPrimitive("Design review"), args["text"])
        assertEquals(JsonPrimitive("2026-12-04T15:55"), args["when"])
        assertEquals(1, syncsEnqueued)
    }

    @Test fun errorResultIsFalse() = runTest {
        val client = FakeMcpClient(call = { _, _ -> ToolResult(listOf("bad time"), isError = true) })
        assertFalse(remindMe(settingsWithServer()) { client }.create("Design review", at))
        assertEquals(0, syncsEnqueued)
    }

    @Test fun ioExceptionIsFalse() = runTest {
        val client = FakeMcpClient(call = { _, _ -> throw IOException("down") })
        assertFalse(remindMe(settingsWithServer()) { client }.create("Design review", at))
        assertEquals(0, syncsEnqueued)
    }

    @Test fun unavailableWithoutServerUrl() = runTest {
        val r = remindMe(settingsWithServer(url = null)) { FakeMcpClient() }
        assertFalse(r.available().first())
    }

    @Test fun unavailableWithoutToken() = runTest {
        val r = remindMe(settingsWithServer(token = null)) { FakeMcpClient() }
        assertFalse(r.available().first())
    }

    @Test fun availableWithUrlAndToken() = runTest {
        val r = remindMe(settingsWithServer()) { FakeMcpClient() }
        assertTrue(r.available().first())
    }
}
