package co.dbdigital.alfred.data

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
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
)

class SettingsRepository(
    private val dataStore: DataStore<Preferences>,
    private val cipher: KeyCipher,
) {
    val settings: Flow<AlfredSettings> = dataStore.data.map { p ->
        AlfredSettings(
            apiKey = p[API_KEY]?.let(::decryptOrNull),
            model = p[MODEL] ?: DEFAULT_MODEL,
            effort = p[EFFORT]?.let { v -> Effort.entries.firstOrNull { it.wire == v } } ?: Effort.LOW,
            defaultCalendarId = p[CALENDAR_ID],
            voiceName = p[VOICE],
        )
    }

    private fun decryptOrNull(stored: String): String? = try {
        cipher.decrypt(stored)
    } catch (e: GeneralSecurityException) {
        Log.w(TAG, "Stored API key could not be decrypted; treating as unset (${e.javaClass.simpleName})")
        null
    } catch (e: ProviderException) {
        Log.w(TAG, "Keystore provider failed while decrypting API key; treating as unset (${e.javaClass.simpleName})")
        null
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "Stored API key is malformed; treating as unset (${e.javaClass.simpleName})")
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

    suspend fun setVoiceName(name: String?) {
        dataStore.edit { if (name.isNullOrBlank()) it.remove(VOICE) else it[VOICE] = name }
    }

    companion object {
        private const val TAG = "Alfred/Settings"
        const val DEFAULT_MODEL = "claude-opus-5-5"
        private val API_KEY = stringPreferencesKey("api_key")
        private val MODEL = stringPreferencesKey("model")
        private val EFFORT = stringPreferencesKey("effort")
        private val CALENDAR_ID = longPreferencesKey("default_calendar_id")
        private val VOICE = stringPreferencesKey("voice_name")
    }
}
