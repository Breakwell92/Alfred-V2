package co.dbdigital.alfred.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.dbdigital.alfred.data.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(repo: SettingsRepository) : ViewModel() {
    val apiKeySet: StateFlow<Boolean> = repo.settings
        .map { !it.apiKey.isNullOrBlank() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val serverConfigured: StateFlow<Boolean> = repo.settings
        .map { !it.serverUrl.isNullOrBlank() && !it.serverToken.isNullOrBlank() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
}
