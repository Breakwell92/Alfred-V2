package co.dbdigital.alfred.ui.people

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.dbdigital.alfred.lists.FactEntity
import co.dbdigital.alfred.lists.GiftIdeaEntity
import co.dbdigital.alfred.lists.PersonEntity
import co.dbdigital.alfred.memory.MemoryRepository
import co.dbdigital.alfred.people.AddResult
import co.dbdigital.alfred.people.Birthday
import co.dbdigital.alfred.people.PeopleRepository
import co.dbdigital.alfred.people.UpdateResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject

const val NO_PEOPLE_MESSAGE = "No one yet. Tell Alfred about someone, or tap + to add them."

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

fun monthName(month: Int): String = MONTHS[month - 1]

/** Days in [month] counting 29 Feb, since a birthday may have no year. */
fun daysInMonth(month: Int): Int = when (month) {
    2 -> 29
    4, 6, 9, 11 -> 30
    else -> 31
}

/** "14 Mar", or "14 Mar 1990" with a year; null without a month and day. */
fun formatBirthday(month: Int?, day: Int?, year: Int?): String? {
    if (month == null || day == null || month !in 1..12) return null
    return listOfNotNull(day.toString(), monthName(month), year?.toString()).joinToString(" ")
}

private val birthdayLineFormat = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

/** "Birthday · Fri 11 Dec", the Coming up line. */
fun birthdayLine(date: LocalDate): String = "Birthday · ${date.format(birthdayLineFormat)}"

fun deleteQuestion(name: String) = "Delete $name and their gift ideas?"

fun alreadyHaveMessage(name: String) = "You already have ${name.trim()}."

fun parseNicknames(text: String): List<String> = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }

fun nicknamesText(nicknames: List<String>): String = nicknames.joinToString(", ")

const val INVALID_DATE_MESSAGE = "That isn't a real date."

/** A birthday form read: valid (possibly no birthday at all) or not a real date. */
sealed interface BirthdayParse {
    data class Valid(val birthday: Birthday?) : BirthdayParse
    data object Invalid : BirthdayParse
}

/** Month and day together (or neither), a day the month has (29 Feb is fine) and a blank or four-digit year. */
fun parseBirthday(month: Int?, day: Int?, year: String): BirthdayParse {
    val y = year.trim()
    // Month and day both cleared means no birthday, whatever the year field still holds.
    if (month == null && day == null) return BirthdayParse.Valid(null)
    if (month == null || day == null || day > daysInMonth(month)) return BirthdayParse.Invalid
    val yearValue = if (y.isEmpty()) null else y.toIntOrNull()?.takeIf { it in 1000..9999 } ?: return BirthdayParse.Invalid
    return BirthdayParse.Valid(Birthday(month, day, yearValue))
}

/** People whose name or any nickname contains [query], ignoring case; a blank query keeps everyone. */
fun filterPeople(people: List<PersonEntity>, query: String): List<PersonEntity> {
    val q = query.trim()
    if (q.isEmpty()) return people
    return people.filter { p -> p.name.contains(q, ignoreCase = true) || p.nicknames.any { it.contains(q, ignoreCase = true) } }
}

data class PeopleState(val loaded: Boolean = false, val people: List<PersonEntity> = emptyList())

@HiltViewModel
class PeopleViewModel @Inject constructor(private val repo: PeopleRepository) : ViewModel() {
    val state: StateFlow<PeopleState> = repo.people()
        .map { PeopleState(loaded = true, people = it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PeopleState())

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    private val _pendingDelete = MutableStateFlow<PersonEntity?>(null)
    val pendingDelete: StateFlow<PersonEntity?> = _pendingDelete

    private val _birthdayMessage = MutableStateFlow<String?>(null)
    val birthdayMessage: StateFlow<String?> = _birthdayMessage

    fun clearMessage() {
        _message.value = null
    }

    fun clearBirthdayMessage() {
        _birthdayMessage.value = null
    }

    /**
     * Adds a person; [onAdded] runs on success. A duplicate name sets [message] and an invalid
     * birthday sets [birthdayMessage]; either way nothing is added.
     */
    fun addPerson(name: String, relationship: String?, month: Int?, day: Int?, year: String, onAdded: () -> Unit = {}) {
        if (name.isBlank()) return
        val birthday = when (val parsed = parseBirthday(month, day, year)) {
            is BirthdayParse.Valid -> parsed.birthday
            BirthdayParse.Invalid -> {
                _birthdayMessage.value = INVALID_DATE_MESSAGE
                return
            }
        }
        _birthdayMessage.value = null
        viewModelScope.launch {
            when (val result = repo.addPerson(name, relationship, birthday)) {
                is AddResult.Added -> {
                    _message.value = null
                    onAdded()
                }
                is AddResult.AlreadyExists -> _message.value = alreadyHaveMessage(result.person.name)
            }
        }
    }

    fun requestDelete(person: PersonEntity) {
        _pendingDelete.value = person
    }

    fun cancelDelete() {
        _pendingDelete.value = null
    }

    fun confirmDelete() {
        val person = _pendingDelete.value ?: return
        _pendingDelete.value = null
        viewModelScope.launch { repo.deletePerson(person.id) }
    }
}

/** The editable fields of a person, as the detail form holds them. */
data class PersonEdit(
    val name: String,
    val relationship: String,
    val nicknames: String,
    val month: Int?,
    val day: Int?,
    val year: String,
    val notes: String,
) {
    companion object {
        fun from(p: PersonEntity) = PersonEdit(
            name = p.name,
            relationship = p.relationship.orEmpty(),
            nicknames = nicknamesText(p.nicknames),
            month = p.birthdayMonth,
            day = p.birthdayDay,
            year = p.birthdayYear?.toString().orEmpty(),
            notes = p.notes.orEmpty(),
        )
    }
}

data class PersonDetailState(
    val loaded: Boolean = false,
    /** Null when the person no longer exists. */
    val person: PersonEntity? = null,
    /** Unbought ideas first. */
    val gifts: List<GiftIdeaEntity> = emptyList(),
    /** What Alfred remembers about this person, most recently updated first. */
    val facts: List<FactEntity> = emptyList(),
)

@HiltViewModel
class PersonDetailViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val repo: PeopleRepository,
    memory: MemoryRepository,
) : ViewModel() {
    private val personId: String = checkNotNull(savedState["id"])

    val state: StateFlow<PersonDetailState> = combine(repo.person(personId), repo.giftIdeas(personId), memory.facts()) { person, gifts, facts ->
        PersonDetailState(
            loaded = true,
            person = person,
            gifts = gifts.sortedBy { it.bought },
            facts = facts.filter { it.personId == personId },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PersonDetailState())

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    private val _birthdayMessage = MutableStateFlow<String?>(null)
    val birthdayMessage: StateFlow<String?> = _birthdayMessage

    private val _pendingDelete = MutableStateFlow(false)
    val pendingDelete: StateFlow<Boolean> = _pendingDelete

    private val _baseline = MutableStateFlow<PersonEdit?>(null)

    /** The stored person as a form; it follows the row, whatever the draft holds. */
    val baseline: StateFlow<PersonEdit?> = _baseline

    private val _draft = MutableStateFlow<PersonEdit?>(null)

    /** The user's form. Set once from the stored person, then only changed by the user, so a sync can't wipe it. */
    val draft: StateFlow<PersonEdit?> = _draft

    init {
        viewModelScope.launch {
            repo.person(personId).collect { person ->
                if (person != null) {
                    val stored = PersonEdit.from(person)
                    val untouched = _draft.value == null || _draft.value == _baseline.value
                    _baseline.value = stored
                    if (untouched) _draft.value = stored
                }
            }
        }
    }

    fun clearMessage() {
        _message.value = null
    }

    /** Replaces the draft; changing the birthday fields clears the birthday message. */
    fun edit(edit: PersonEdit) {
        val old = _draft.value
        if (old != null && (old.month != edit.month || old.day != edit.day || old.year != edit.year)) {
            _birthdayMessage.value = null
        }
        _draft.value = edit
    }

    fun save(edit: PersonEdit, onSaved: () -> Unit = {}) {
        val name = edit.name.trim()
        if (name.isEmpty()) return
        val birthday = when (val parsed = parseBirthday(edit.month, edit.day, edit.year)) {
            is BirthdayParse.Valid -> parsed.birthday
            BirthdayParse.Invalid -> {
                _birthdayMessage.value = INVALID_DATE_MESSAGE
                return
            }
        }
        _birthdayMessage.value = null
        viewModelScope.launch {
            val result = repo.updatePerson(
                personId,
                name = name,
                relationship = edit.relationship,
                birthday = birthday,
                nicknames = parseNicknames(edit.nicknames),
                notes = edit.notes,
                clearBirthday = birthday == null,
            )
            if (result == UpdateResult.NameTaken) _message.value = alreadyHaveMessage(name)
            else {
                _message.value = null
                // What was saved, as the stored row will read back, so Save goes quiet at once.
                _draft.value = PersonEdit(
                    name = name,
                    relationship = edit.relationship.trim(),
                    nicknames = nicknamesText(parseNicknames(edit.nicknames)),
                    month = birthday?.month,
                    day = birthday?.day,
                    year = birthday?.year?.toString().orEmpty(),
                    notes = edit.notes.trim(),
                )
                onSaved()
            }
        }
    }

    fun requestDelete() {
        _pendingDelete.value = true
    }

    fun cancelDelete() {
        _pendingDelete.value = false
    }

    fun confirmDelete() {
        _pendingDelete.value = false
        viewModelScope.launch { repo.deletePerson(personId) }
    }

    fun addGiftIdea(idea: String) {
        if (idea.isBlank()) return
        viewModelScope.launch { repo.addGiftIdea(personId, idea) }
    }

    fun setBought(id: String, bought: Boolean) {
        viewModelScope.launch { repo.setBought(id, bought) }
    }

    fun deleteGiftIdea(id: String) {
        viewModelScope.launch { repo.deleteGiftIdea(id) }
    }
}
