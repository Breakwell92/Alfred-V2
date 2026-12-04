package co.dbdigital.alfred.ui.memory

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.dbdigital.alfred.lists.FactEntity
import co.dbdigital.alfred.memory.MemoryRepository
import co.dbdigital.alfred.people.PeopleRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject

const val NO_FACTS_MESSAGE = "Alfred hasn't remembered anything yet."

/** "car_reg" becomes "Car reg". */
fun humaniseKey(key: String): String =
    key.replace('_', ' ').trim().replaceFirstChar { it.uppercase() }

enum class FactFilter { ALL, SAID, EXTRACTED }

/** Facts matching [filter] (SAID is anything not extracted) and [query] on key or value, ignoring case. */
fun filterFacts(facts: List<FactEntity>, filter: FactFilter, query: String): List<FactEntity> {
    val q = query.trim()
    return facts.filter { fact ->
        val sourceOk = when (filter) {
            FactFilter.ALL -> true
            FactFilter.SAID -> fact.source != "extracted"
            FactFilter.EXTRACTED -> fact.source == "extracted"
        }
        sourceOk && (
            q.isEmpty() ||
                fact.key.contains(q, ignoreCase = true) ||
                humaniseKey(fact.key).contains(q, ignoreCase = true) ||
                fact.value.contains(q, ignoreCase = true)
            )
    }
}

private val SUBTITLE_DATE = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

/** "Extracted · 3 Nov" or "Said · 3 Nov", from the fact's last update in [zone]. */
fun factSubtitle(fact: FactEntity, zone: ZoneId): String {
    val source = if (fact.source == "extracted") "Extracted" else "Said"
    return "$source · ${SUBTITLE_DATE.format(Instant.ofEpochMilli(fact.updatedAt).atZone(zone))}"
}

fun forgottenMessage(key: String) = "Forgotten ${humaniseKey(key)}."

data class FactRow(val fact: FactEntity, val title: String, val personName: String?)

data class MemoryState(
    val loaded: Boolean = false,
    /** Facts after search and filter. */
    val rows: List<FactRow> = emptyList(),
    /** Whether any fact exists at all, whatever the search shows. */
    val hasFacts: Boolean = false,
)

@HiltViewModel
class MemoryViewModel @Inject constructor(
    private val memory: MemoryRepository,
    people: PeopleRepository,
) : ViewModel() {
    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query

    private val _filter = MutableStateFlow(FactFilter.ALL)
    val filter: StateFlow<FactFilter> = _filter

    private val _editing = MutableStateFlow<FactEntity?>(null)

    /** The fact whose edit dialog is open. */
    val editing: StateFlow<FactEntity?> = _editing

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    val state: StateFlow<MemoryState> = combine(
        memory.facts(), people.people(), _query, _filter,
    ) { facts, persons, query, filter ->
        val names = persons.associate { it.id to it.name }
        val rows = filterFacts(facts, filter, query)
            .map { FactRow(it, humaniseKey(it.key), it.personId?.let(names::get)) }
        MemoryState(loaded = true, rows = rows, hasFacts = facts.isNotEmpty())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MemoryState())

    fun setQuery(query: String) {
        _query.value = query
    }

    fun setFilter(filter: FactFilter) {
        _filter.value = filter
    }

    fun startEdit(fact: FactEntity) {
        _editing.value = fact
    }

    fun cancelEdit() {
        _editing.value = null
    }

    /** Saves the open edit: the fact becomes `said`. A blank value saves nothing. */
    fun saveEdit(value: String, pinned: Boolean) {
        val fact = _editing.value ?: return
        if (value.isBlank()) return
        _editing.value = null
        viewModelScope.launch { memory.editFact(fact.id, value, pinned) }
    }

    fun delete(fact: FactEntity) {
        _message.value = forgottenMessage(fact.key)
        viewModelScope.launch { memory.deleteFact(fact.id) }
    }

    fun clearMessage() {
        _message.value = null
    }
}
