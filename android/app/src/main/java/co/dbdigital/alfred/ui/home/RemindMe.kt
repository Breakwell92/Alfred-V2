package co.dbdigital.alfred.ui.home

import co.dbdigital.alfred.data.SettingsRepository
import co.dbdigital.alfred.lists.ListsRepository
import co.dbdigital.alfred.remote.McpToolSource
import co.dbdigital.alfred.remote.RemoteStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.ZonedDateTime
import javax.inject.Inject

/** Home's "Remind me at HH:MM": sets a reminder through the server's `add_reminder` tool. */
class RemindMe @Inject constructor(
    private val mcp: McpToolSource,
    private val lists: ListsRepository,
    private val settings: SettingsRepository,
) {
    /** True when the server address and token are both set. */
    fun available(): Flow<Boolean> = settings.settings
        .map { !it.serverUrl.isNullOrBlank() && !it.serverToken.isNullOrBlank() }
        .distinctUntilChanged()

    /** Sets a reminder for [text] at [at]; true when the server took it. A sync then schedules it here. */
    suspend fun create(text: String, at: ZonedDateTime): Boolean = try {
        // The MCP client is built by a fetch (the overlay does one per open); make one if none is ready.
        if (mcp.status.value != RemoteStatus.Ok) {
            mcp.prefetch()
            mcp.awaitTools(McpToolSource.CALL_TIMEOUT_MS)
        }
        val result = mcp.callTool(
            TOOL,
            buildJsonObject {
                put("text", text)
                put("when", reminderWhenArg(at))
            },
        )
        if (!result.isError) lists.requestSync()
        !result.isError
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    private companion object {
        const val TOOL = "add_reminder"
    }
}
