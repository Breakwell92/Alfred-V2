package co.dbdigital.alfred.ui.memory

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.dbdigital.alfred.lists.FactEntity
import co.dbdigital.alfred.memory.MemoryRepository
import co.dbdigital.alfred.people.PeopleRepository
import co.dbdigital.alfred.ui.people.monthName
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject

const val NO_FACTS_MESSAGE = "Alfred hasn't remembered anything yet."

/** "car_reg" becomes "Car reg". */
fun humaniseKey(key: String): String =
    key.replace('_', ' ').trim().replaceFirstChar { it.uppercase() }

/** "Updated today" for the same day as [now], otherwise "Updated 3 Dec", in [zone]. */
fun updatedLabel(updatedAt: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val then = Instant.ofEpochMilli(updatedAt).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return if (then == today) "Updated today" else "Updated ${then.dayOfMonth} ${monthName(then.monthValue)}"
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

    private val _extractedOnly = MutableStateFlow(false)
    val extractedOnly: StateFlow<Boolean> = _extractedOnly

    private val _editing = MutableStateFlow<FactEntity?>(null)

    /** The fact whose edit dialog is open. */
    val editing: StateFlow<FactEntity?> = _editing

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    val state: StateFlow<MemoryState> = combine(
        memory.facts(), people.people(), _query, _extractedOnly,
    ) { facts, persons, query, extractedOnly ->
        val names = persons.associate { it.id to it.name }
        val q = query.trim()
        val rows = facts.asSequence()
            .filter { !extractedOnly || it.source == "extracted" }
            .map { FactRow(it, humaniseKey(it.key), it.personId?.let(names::get)) }
            .filter { q.isEmpty() || it.title.contains(q, ignoreCase = true) || it.fact.value.contains(q, ignoreCase = true) }
            .toList()
        MemoryState(loaded = true, rows = rows, hasFacts = facts.isNotEmpty())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MemoryState())

    fun setQuery(query: String) {
        _query.value = query
    }

    fun setExtractedOnly(on: Boolean) {
        _extractedOnly.value = on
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
