package co.dbdigital.alfred.remote

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import co.dbdigital.alfred.data.FakeKeyCipher
import co.dbdigital.alfred.data.SettingsRepository
import co.dbdigital.alfred.tools.ToolDefinition
import co.dbdigital.alfred.tools.ToolResult
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** In-memory DataStore so settings reads stay on virtual time. */
class FakePreferencesDataStore : DataStore<Preferences> {
    private val state = MutableStateFlow(emptyPreferences())
    override val data: Flow<Preferences> = state
    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        val next = transform(state.value)
        state.value = next
        return next
    }
}

suspend fun settingsWithServer(url: String? = "https://mac.example.ts.net", token: String? = "tok"): SettingsRepository =
    SettingsRepository(FakePreferencesDataStore(), FakeKeyCipher()).apply { setServer(url, token) }

/** Scripted MCP client: [list] and [call] run on every request. */
class FakeMcpClient(
    private val list: suspend () -> List<ToolDefinition> = { listOf(tool("ping")) },
    private val call: suspend (String, JsonObject) -> ToolResult = { name, _ -> ToolResult(listOf("ok:$name")) },
) : McpClient {
    var closed = false
    val calls = mutableListOf<String>()
    override suspend fun listTools(): List<ToolDefinition> = list()
    override suspend fun callTool(name: String, args: JsonObject): ToolResult {
        calls += name
        return call(name, args)
    }
    override suspend fun close() {
        closed = true
    }
}

fun tool(name: String) = ToolDefinition(name, "remote $name", buildJsonObject { })

class McpToolSourceTest {
    private fun TestScope.source(
        settings: SettingsRepository,
        onReminderToolUsed: () -> Unit = {},
        client: () -> McpClient,
    ): McpToolSource = McpToolSource({ _, _ -> client() }, settings, backgroundScope, onReminderToolUsed)

    @Test
    fun listsToolsFromClient() = runTest {
        val s = source(settingsWithServer()) { FakeMcpClient(list = { listOf(tool("ping"), tool("list_items")) }) }
        s.prefetch()
        assertEquals(listOf("ping", "list_items"), s.awaitTools(4000).map { it.name })
        assertEquals(listOf("ping", "list_items"), s.listTools().map { it.name })
        assertEquals(RemoteStatus.Ok, s.status.value)
        assertEquals("server", s.id)
    }

    @Test
    fun unreachableServerGivesNoToolsAndUnavailable() = runTest {
        val s = source(settingsWithServer()) { FakeMcpClient(list = { throw IOException("connect refused") }) }
        s.prefetch()
        assertEquals(emptyList<ToolDefinition>(), s.awaitTools(4000))
        assertEquals(emptyList<ToolDefinition>(), s.listTools())
        assertEquals(RemoteStatus.Unavailable, s.status.value)
    }

    @Test
    fun notConfiguredGivesNoTools() = runTest {
        var built = 0
        val s = source(settingsWithServer(url = null, token = null)) { built++; FakeMcpClient() }
        s.prefetch()
        assertEquals(emptyList<ToolDefinition>(), s.awaitTools(4000))
        assertEquals(emptyList<ToolDefinition>(), s.listTools())
        assertEquals(RemoteStatus.NotConfigured, s.status.value)
        assertEquals(0, built)
    }

    @Test
    fun awaitToolsGivesUpAtDeadlineAndMarksUnavailable() = runTest {
        val s = source(settingsWithServer()) { FakeMcpClient(list = { awaitCancellation() }) }
        s.prefetch()
        val start = testScheduler.currentTime
        assertEquals(emptyList<ToolDefinition>(), s.awaitTools(4000))
        assertEquals(4000, testScheduler.currentTime - start)
        assertEquals(RemoteStatus.Unavailable, s.status.value)
    }

    @Test
    fun callTimesOutAsErrorResult() = runTest {
        val s = source(settingsWithServer()) {
            FakeMcpClient(call = { _, _ -> delay(11_000); ToolResult(listOf("late")) })
        }
        s.prefetch()
        s.awaitTools(4000)
        val start = testScheduler.currentTime
        val result = s.callTool("ping", buildJsonObject { })
        assertTrue(result.isError)
        assertEquals(listOf("The Alfred server didn't answer."), result.content)
        assertEquals(10_000, testScheduler.currentTime - start)
        assertFalse(s.usedListTool.value)
    }

    @Test
    fun callIoFailureIsErrorResult() = runTest {
        val s = source(settingsWithServer()) { FakeMcpClient(call = { _, _ -> throw IOException("reset") }) }
        s.prefetch()
        s.awaitTools(4000)
        val result = s.callTool("ping", buildJsonObject { })
        assertEquals(ToolResult(listOf("The Alfred server didn't answer."), isError = true), result)
    }

    @Test
    fun rejectedTokenIsErrorResultAndUnavailable() = runTest {
        val s = source(settingsWithServer()) { FakeMcpClient(call = { _, _ -> throw McpAuthException() }) }
        s.prefetch()
        s.awaitTools(4000)
        val result = s.callTool("ping", buildJsonObject { })
        assertEquals(
            ToolResult(listOf("The Alfred server rejected Alfred's token. Check it in Settings."), isError = true),
            result,
        )
        assertEquals(RemoteStatus.Unavailable, s.status.value)
    }

    @Test
    fun rejectedTokenOnListIsUnavailable() = runTest {
        val s = source(settingsWithServer()) { FakeMcpClient(list = { throw McpAuthException() }) }
        s.prefetch()
        assertEquals(emptyList<ToolDefinition>(), s.awaitTools(4000))
        assertEquals(RemoteStatus.Unavailable, s.status.value)
    }

    @Test
    fun successfulCallSetsUsedListTool() = runTest {
        val s = source(settingsWithServer()) { FakeMcpClient() }
        s.prefetch()
        s.awaitTools(4000)
        assertFalse(s.usedListTool.value)
        assertEquals(ToolResult(listOf("ok:ping")), s.callTool("ping", buildJsonObject { }))
        assertTrue(s.usedListTool.value)
        assertTrue(s.consumeUsedListTool())
        assertFalse(s.usedListTool.value)
        assertFalse(s.consumeUsedListTool())
    }

    @Test
    fun eachPrefetchBuildsFreshClientAndClosesPrevious() = runTest {
        val clients = mutableListOf<FakeMcpClient>()
        var names = listOf("ping")
        val s = source(settingsWithServer()) { FakeMcpClient(list = { names.map(::tool) }).also { clients += it } }
        s.prefetch()
        s.awaitTools(4000)
        names = listOf("ping", "add_item")
        s.prefetch()
        assertEquals(listOf("ping", "add_item"), s.awaitTools(4000).map { it.name })
        runCurrent()
        assertEquals(2, clients.size)
        assertTrue(clients[0].closed)
        assertFalse(clients[1].closed)
        s.callTool("ping", buildJsonObject { })
        assertEquals(emptyList<String>(), clients[0].calls)
        assertEquals(listOf("ping"), clients[1].calls)
    }

    @Test
    fun recoversWhenServerComesBack() = runTest {
        var up = false
        val s = source(settingsWithServer()) {
            FakeMcpClient(list = { if (up) listOf(tool("ping")) else throw IOException("down") })
        }
        s.prefetch()
        s.awaitTools(4000)
        assertEquals(RemoteStatus.Unavailable, s.status.value)
        up = true
        s.prefetch()
        assertEquals(listOf("ping"), s.awaitTools(4000).map { it.name })
        assertEquals(RemoteStatus.Ok, s.status.value)
    }

    @Test
    fun addReminder_success_triggersSync() = runTest {
        var syncs = 0
        val s = source(settingsWithServer(), { syncs++ }) { FakeMcpClient() }
        s.prefetch()
        s.awaitTools(4000)
        for (name in listOf("add_reminder", "cancel_reminder", "snooze_reminder")) s.callTool(name, buildJsonObject { })
        assertEquals(3, syncs)
    }

    @Test
    fun addReminder_error_doesNotTriggerSync() = runTest {
        var syncs = 0
        val failing = FakeMcpClient(call = { _, _ -> ToolResult(listOf("That time has already passed."), isError = true) })
        val s = source(settingsWithServer(), { syncs++ }) { failing }
        s.prefetch()
        s.awaitTools(4000)
        s.callTool("add_reminder", buildJsonObject { })
        assertEquals(0, syncs)
    }

    @Test
    fun otherTool_doesNotTriggerReminderSync() = runTest {
        var syncs = 0
        val s = source(settingsWithServer(), { syncs++ }) { FakeMcpClient() }
        s.prefetch()
        s.awaitTools(4000)
        for (name in listOf("add_item", "list_reminders", "ping")) s.callTool(name, buildJsonObject { })
        assertEquals(0, syncs)
    }
}
