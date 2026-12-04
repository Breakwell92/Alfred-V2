package co.dbdigital.alfred.ui.lists

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.dbdigital.alfred.data.SettingsRepository
import co.dbdigital.alfred.lists.ItemEntity
import co.dbdigital.alfred.lists.ListSummary
import co.dbdigital.alfred.lists.ListsRepository
import co.dbdigital.alfred.lists.SyncResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class Progress(val done: Int, val total: Int) {
    /** Whole percent done, rounded down; 0 for an empty list. */
    val percent: Int get() = if (total == 0) 0 else done * 100 / total
}

fun progressOf(items: List<ItemEntity>): Progress = Progress(items.count { it.done }, items.size)

/** Open items first in their existing order, then done ones (stable sort). */
fun orderedItems(items: List<ItemEntity>): List<ItemEntity> = items.sortedBy { it.done }

data class OverviewState(
    /** False until the first real values have arrived, so the screen does not flash "no lists". */
    val loaded: Boolean = false,
    val configured: Boolean = false,
    val lists: List<ListSummary> = emptyList(),
    /** The tab shown: the remembered list if it still exists, else the first. Null when there are no lists. */
    val selectedId: String? = null,
    /** Items of the selected list, open first. */
    val items: List<ItemEntity> = emptyList(),
    /** The last sync failed, so what is shown is the saved copy. */
    val offline: Boolean = false,
    /** The server rejected the token, so edits cannot sync until it is fixed in Settings. */
    val tokenRejected: Boolean = false,
)

private const val SELECTED_KEY = "selectedList"

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ListsViewModel @Inject constructor(
    private val repo: ListsRepository,
    settings: SettingsRepository,
    private val savedState: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {
    private val selectedId: Flow<String?> = combine(
        repo.lists(),
        savedState.getStateFlow<String?>(SELECTED_KEY, null),
    ) { lists, saved -> (lists.firstOrNull { it.id == saved } ?: lists.firstOrNull())?.id }
        .distinctUntilChanged()

    private val selectedItems: Flow<List<ItemEntity>> = selectedId.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else repo.items(id).map(::orderedItems)
    }

    val state: StateFlow<OverviewState> = combine(
        settings.settings.map { !it.serverUrl.isNullOrBlank() && !it.serverToken.isNullOrBlank() },
        repo.lists(),
        repo.lastSyncResult,
        selectedId,
        selectedItems,
    ) { configured, lists, result, selected, items ->
        OverviewState(
            loaded = true,
            configured = configured,
            lists = lists,
            selectedId = selected,
            items = items,
            offline = configured && result == SyncResult.Offline,
            tokenRejected = configured && result == SyncResult.AuthFailed,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OverviewState())

    private var refreshJob: Job? = null

    fun select(listId: String) {
        savedState[SELECTED_KEY] = listId
    }

    fun setDone(itemId: String, done: Boolean) {
        viewModelScope.launch { repo.setDone(itemId, done) }
    }

    fun deleteItem(itemId: String) {
        viewModelScope.launch { repo.deleteItem(itemId) }
    }

    fun addItem(text: String) {
        val id = state.value.selectedId ?: return
        if (text.isBlank()) return
        viewModelScope.launch { repo.addItem(id, text) }
    }

    init {
        refresh()
    }

    /**
     * Syncs now, so the overview is fresh and the offline note reflects reality. Called on
     * creation and whenever the screen resumes; a call while a refresh is still running is
     * dropped (the repository's lock would only queue a redundant second sync).
     */
    fun refresh() {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch { repo.sync() }
    }
}

data class DetailState(
    val loaded: Boolean = false,
    /** Null when the list no longer exists (deleted on the server). */
    val name: String? = null,
    val items: List<ItemEntity> = emptyList(),
)

@HiltViewModel
class ListDetailViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val repo: ListsRepository,
) : ViewModel() {
    private val listId: String = checkNotNull(savedState["id"])

    val state: StateFlow<DetailState> = combine(repo.lists(), repo.items(listId)) { lists, items ->
        DetailState(
            loaded = true,
            name = lists.firstOrNull { it.id == listId }?.name,
            items = orderedItems(items),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DetailState())

    fun setDone(itemId: String, done: Boolean) {
        viewModelScope.launch { repo.setDone(itemId, done) }
    }

    fun deleteItem(itemId: String) {
        viewModelScope.launch { repo.deleteItem(itemId) }
    }

    fun addItem(text: String) {
        if (text.isBlank()) return
        viewModelScope.launch { repo.addItem(listId, text) }
    }
}
