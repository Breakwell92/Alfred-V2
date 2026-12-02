package co.dbdigital.alfred.lists

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import kotlinx.coroutines.flow.first

/** Remembers the last server `rev` the phone has applied, its next sync's `since`. */
class SyncStateStore(private val dataStore: DataStore<Preferences>) {
    suspend fun since(): Long = dataStore.data.first()[SINCE] ?: 0L

    suspend fun setSince(rev: Long) {
        dataStore.edit { it[SINCE] = rev }
    }

    companion object {
        /**
         * Also cleared by [co.dbdigital.alfred.data.SettingsRepository.setServer] when the URL
         * changes. M2 used `lists_since`; an M2 app ignored people and facts in responses and may
         * have moved past them, so M3 starts again from 0 under a new key (one full re-pull).
         */
        val SINCE = longPreferencesKey("sync_since")
    }
}
