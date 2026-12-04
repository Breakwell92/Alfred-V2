package co.dbdigital.alfred.ui.tools

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.dbdigital.alfred.data.AlfredSettings
import co.dbdigital.alfred.data.Effort
import co.dbdigital.alfred.data.SettingsRepository
import co.dbdigital.alfred.lists.ListsRepository
import co.dbdigital.alfred.memory.ExtractionQueue
import co.dbdigital.alfred.reminders.ReminderScheduler
import co.dbdigital.alfred.remote.HttpMcpClient
import co.dbdigital.alfred.remote.McpAuthException
import co.dbdigital.alfred.remote.normaliseServerUrl
import co.dbdigital.alfred.speech.AndroidSpeechOutput
import co.dbdigital.alfred.speech.VoiceOption
import co.dbdigital.alfred.tools.local.calendar.CalendarGateway
import co.dbdigital.alfred.tools.local.calendar.CalendarInfo
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import java.io.IOException
import javax.inject.Inject

enum class ServerState { NOT_SET_UP, CHECKING, ONLINE, OFFLINE }

/** [pingResult] null means the check is still running. */
fun serverState(url: String?, token: String?, pingResult: Boolean?): ServerState = when {
    url.isNullOrBlank() || token.isNullOrBlank() -> ServerState.NOT_SET_UP
    pingResult == null -> ServerState.CHECKING
    pingResult -> ServerState.ONLINE
    else -> ServerState.OFFLINE
}

@HiltViewModel
class ToolsViewModel @Inject constructor(
    private val repo: SettingsRepository,
    private val calendars: CalendarGateway,
    private val speech: AndroidSpeechOutput,
    private val http: OkHttpClient,
    private val lists: ListsRepository,
    private val extraction: ExtractionQueue,
    private val scheduler: ReminderScheduler,
) : ViewModel() {
    /** UK voices the TTS engine offers; null until loaded. */
    val voices = MutableStateFlow<List<VoiceOption>?>(null)

    fun loadVoices() = viewModelScope.launch { voices.value = speech.voices() }

    /** Saves the voice (null = engine default) and plays a sample of it. */
    fun chooseVoice(name: String?) = viewModelScope.launch {
        repo.setVoiceName(name)
        speech.preview(name)
    }

    /** Null until the first value has been read from the store. */
    val settings: StateFlow<AlfredSettings?> =
        repo.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Saves the key; transcripts kept while there was none get extracted now. */
    fun setApiKey(key: String?) = viewModelScope.launch {
        repo.setApiKey(key)
        if (!key.isNullOrBlank()) extraction.resume()
    }
    fun setUserName(name: String?) = viewModelScope.launch { repo.setUserName(name) }
    fun setModel(model: String) = viewModelScope.launch { repo.setModel(model) }
    fun setEffort(effort: Effort) = viewModelScope.launch { repo.setEffort(effort) }

    /** Saves the birthday heads-up and re-plans the notifications that depend on it. */
    fun setBirthdayHeadsUpDays(days: Int) = viewModelScope.launch {
        repo.setBirthdayHeadsUpDays(days)
        scheduler.rescheduleAll()
    }

    /** Writable calendars; null until loaded. */
    val writableCalendars = MutableStateFlow<List<CalendarInfo>?>(null)

    fun loadCalendars() = viewModelScope.launch {
        writableCalendars.value = try {
            calendars.calendars().filter { it.writable }
        } catch (e: SecurityException) {
            emptyList()
        }
    }

    fun setDefaultCalendar(id: Long?) = viewModelScope.launch { repo.setDefaultCalendarId(id) }

    /** Result of the last server save or connection test, shown under the server section. */
    val serverStatus = MutableStateFlow<String?>(null)

    /** Normalises and saves the server URL and token; an invalid URL is not saved and sets [serverStatus]. */
    fun saveServer(url: String, token: String) = viewModelScope.launch {
        if (url.isBlank()) {
            repo.setServer(null, token)
            serverStatus.value = null
            return@launch
        }
        normaliseServerUrl(url)
            .onSuccess {
                repo.setServer(it, token)
                serverStatus.value = "Saved"
                // Pull the lists with the new server/token straight away.
                lists.requestSync()
            }
            .onFailure { serverStatus.value = it.message }
    }

    /** Whether the saved server answered the latest ping; null while checking. */
    val serverPing = MutableStateFlow<Boolean?>(null)

    private var pingJob: Job? = null

    /**
     * Pings the saved server. Call again whenever the saved address or token changes: the
     * previous check is cancelled, so a slow stale answer can't overwrite a newer one.
     */
    fun checkServer() {
        pingJob?.cancel()
        serverPing.value = null
        pingJob = viewModelScope.launch {
            val s = repo.settings.first()
            val url = s.serverUrl
            val token = s.serverToken
            if (url.isNullOrBlank() || token.isNullOrBlank()) return@launch
            val base = normaliseServerUrl(url).getOrElse { serverPing.value = false; return@launch }
            serverPing.value = ping(base, token).first
        }
    }

    /** Pings the server; the pair is whether it answered, and the message to show for the outcome. */
    private suspend fun ping(base: String, token: String): Pair<Boolean, String> {
        val client = HttpMcpClient(base, token.trim(), http)
        return try {
            val result = client.callTool("ping", JsonObject(emptyMap()))
            if (!result.isError && result.content.firstOrNull() == "pong") true to "Connected"
            else false to "Couldn't connect: ${result.content.joinToString(" ").ifBlank { "unexpected reply" }}"
        } catch (e: McpAuthException) {
            false to "Token rejected"
        } catch (e: IOException) {
            false to "Couldn't connect: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            client.close()
        }
    }

    /** Calls the server's ping tool with the given (unsaved) URL and token. */
    fun testConnection(url: String, token: String) = viewModelScope.launch {
        val base = normaliseServerUrl(url).getOrElse { serverStatus.value = it.message; return@launch }
        if (token.isBlank()) { serverStatus.value = "Enter the server token"; return@launch }
        serverStatus.value = "Testing…"
        serverStatus.value = ping(base, token).second
    }
}
