package co.dbdigital.alfred.data

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import co.dbdigital.alfred.lists.SyncStateStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.GeneralSecurityException
import java.security.ProviderException

enum class Effort {
    LOW, MEDIUM, HIGH;

    /** Wire value sent to the API. */
    val wire: String get() = name.lowercase()
}

data class AlfredSettings(
    val apiKey: String?,
    val model: String,
    val effort: Effort,
    val defaultCalendarId: Long?,
    /** TextToSpeech voice name; null uses the engine's default UK voice. */
    val voiceName: String? = null,
    /** Base URL of Alfred's own MCP server, already normalised (e.g. `https://mac.tailnet.ts.net`). */
    val serverUrl: String? = null,
    /** Bearer token for the server; stored encrypted like the API key. */
    val serverToken: String? = null,
    /** Days before a birthday for the heads-up notification (0 = off). */
    val birthdayHeadsUpDays: Int = DEFAULT_HEADS_UP_DAYS,
    /** First name used in Home's greeting; null when unset. */
    val userName: String? = null,
)

const val DEFAULT_HEADS_UP_DAYS = 7
const val MAX_HEADS_UP_DAYS = 30

class SettingsRepository(
    private val dataStore: DataStore<Preferences>,
    private val cipher: KeyCipher,
) {
    val settings: Flow<AlfredSettings> = dataStore.data.map { p ->
        AlfredSettings(
            apiKey = p[API_KEY]?.let { decryptOrNull(it, "API key") },
            model = p[MODEL] ?: DEFAULT_MODEL,
            effort = p[EFFORT]?.let { v -> Effort.entries.firstOrNull { it.wire == v } } ?: Effort.LOW,
            defaultCalendarId = p[CALENDAR_ID],
            voiceName = p[VOICE],
            serverUrl = p[SERVER_URL],
            serverToken = p[SERVER_TOKEN]?.let { decryptOrNull(it, "server token") },
            birthdayHeadsUpDays = (p[HEADS_UP_DAYS] ?: DEFAULT_HEADS_UP_DAYS).coerceIn(0, MAX_HEADS_UP_DAYS),
            userName = p[USER_NAME],
        )
    }

    private fun decryptOrNull(stored: String, what: String): String? = try {
        cipher.decrypt(stored)
    } catch (e: GeneralSecurityException) {
        Log.w(TAG, "Stored $what could not be decrypted; treating as unset (${e.javaClass.simpleName})")
        null
    } catch (e: ProviderException) {
        Log.w(TAG, "Keystore provider failed while decrypting $what; treating as unset (${e.javaClass.simpleName})")
        null
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "Stored $what is malformed; treating as unset (${e.javaClass.simpleName})")
        null
    }

    suspend fun current(): AlfredSettings = settings.first()

    suspend fun setApiKey(key: String?) {
        val trimmed = key?.trim()
        dataStore.edit {
            if (trimmed.isNullOrEmpty()) it.remove(API_KEY) else it[API_KEY] = cipher.encrypt(trimmed)
        }
    }

    suspend fun setModel(model: String) {
        dataStore.edit { it[MODEL] = model }
    }

    suspend fun setEffort(effort: Effort) {
        dataStore.edit { it[EFFORT] = effort.wire }
    }

    suspend fun setDefaultCalendarId(id: Long?) {
        dataStore.edit { if (id == null) it.remove(CALENDAR_ID) else it[CALENDAR_ID] = id }
    }

    suspend fun setBirthdayHeadsUpDays(days: Int) {
        dataStore.edit { it[HEADS_UP_DAYS] = days.coerceIn(0, MAX_HEADS_UP_DAYS) }
    }

    suspend fun setVoiceName(name: String?) {
        dataStore.edit { if (name.isNullOrBlank()) it.remove(VOICE) else it[VOICE] = name }
    }

    suspend fun setUserName(name: String?) {
        val trimmed = name?.trim()
        dataStore.edit { if (trimmed.isNullOrEmpty()) it.remove(USER_NAME) else it[USER_NAME] = trimmed }
    }

    /**
     * Saves the server URL (expected already normalised) and token; blank values clear them.
     * A different URL resets the lists sync position so the next sync pulls everything from
     * the new server (the local cache is kept).
     */
    suspend fun setServer(url: String?, token: String?) {
        val u = url?.trim()
        val t = token?.trim()
        dataStore.edit {
            val newUrl = u?.takeIf { v -> v.isNotEmpty() }
            if (it[SERVER_URL] != newUrl) it.remove(SyncStateStore.SINCE)
            if (newUrl == null) it.remove(SERVER_URL) else it[SERVER_URL] = newUrl
            if (t.isNullOrEmpty()) it.remove(SERVER_TOKEN) else it[SERVER_TOKEN] = cipher.encrypt(t)
        }
    }

    companion object {
        private const val TAG = "Alfred/Settings"
        const val DEFAULT_MODEL = "claude-opus-5-5"
        private val API_KEY = stringPreferencesKey("api_key")
        private val MODEL = stringPreferencesKey("model")
        private val EFFORT = stringPreferencesKey("effort")
        private val CALENDAR_ID = longPreferencesKey("default_calendar_id")
        private val VOICE = stringPreferencesKey("voice_name")
        private val SERVER_URL = stringPreferencesKey("server_url")
        private val HEADS_UP_DAYS = intPreferencesKey("birthday_heads_up_days")
        private val USER_NAME = stringPreferencesKey("user_name")
        private val SERVER_TOKEN = stringPreferencesKey("server_token")
    }
}
