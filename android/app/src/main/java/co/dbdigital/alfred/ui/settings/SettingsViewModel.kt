package co.dbdigital.alfred.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.dbdigital.alfred.data.AlfredSettings
import co.dbdigital.alfred.data.Effort
import co.dbdigital.alfred.data.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repo: SettingsRepository,
) : ViewModel() {
    /** Null until the first value has been read from the store. */
    val settings: StateFlow<AlfredSettings?> =
        repo.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setApiKey(key: String?) = viewModelScope.launch { repo.setApiKey(key) }
    fun setModel(model: String) = viewModelScope.launch { repo.setModel(model) }
    fun setEffort(effort: Effort) = viewModelScope.launch { repo.setEffort(effort) }
}
