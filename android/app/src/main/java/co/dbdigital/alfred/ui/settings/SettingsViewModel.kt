package co.dbdigital.alfred.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.dbdigital.alfred.data.AlfredSettings
import co.dbdigital.alfred.data.Effort
import co.dbdigital.alfred.data.SettingsRepository
import co.dbdigital.alfred.speech.AndroidSpeechOutput
import co.dbdigital.alfred.speech.VoiceOption
import co.dbdigital.alfred.tools.local.calendar.CalendarGateway
import co.dbdigital.alfred.tools.local.calendar.CalendarInfo
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repo: SettingsRepository,
    private val calendars: CalendarGateway,
    private val speech: AndroidSpeechOutput,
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

    fun setApiKey(key: String?) = viewModelScope.launch { repo.setApiKey(key) }
    fun setModel(model: String) = viewModelScope.launch { repo.setModel(model) }
    fun setEffort(effort: Effort) = viewModelScope.launch { repo.setEffort(effort) }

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
}
