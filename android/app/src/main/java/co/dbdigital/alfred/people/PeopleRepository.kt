package co.dbdigital.alfred.people

import co.dbdigital.alfred.lists.GiftIdeaEntity
import co.dbdigital.alfred.lists.PeopleDao
import co.dbdigital.alfred.lists.PersonEntity
import co.dbdigital.alfred.lists.SyncEngine
import co.dbdigital.alfred.lists.uuidV7
import kotlinx.coroutines.flow.Flow

/** A birthday; [year] is optional (29 Feb is fine without one). */
data class Birthday(val month: Int, val day: Int, val year: Int? = null)

sealed interface AddResult {
    data class Added(val person: PersonEntity) : AddResult

    /** A live person already has this name (by [personKey]); nothing was written. */
    data class AlreadyExists(val person: PersonEntity) : AddResult
}

enum class UpdateResult { Updated, NameTaken, NotFound }

/**
 * The name key the server matches people on (`person_key`): lowercase, punctuation dropped,
 * whitespace collapsed. "Kate O'Brien" and "kate  obrien" are the same person.
 */
fun personKey(name: String): String = buildString {
    for (c in name) {
        when {
            c.isLetterOrDigit() -> append(c.lowercase())
            c.isWhitespace() -> append(' ')
        }
    }
}.split(' ').filter { it.isNotEmpty() }.joinToString(" ")

/**
 * People and their gift ideas, cached in Room and synced by [SyncEngine]. Each edit writes a
 * dirty row and requests a sync.
 */
class PeopleRepository(
    private val dao: PeopleDao,
    private val engine: SyncEngine,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Live people, sorted by name. */
    fun people(): Flow<List<PersonEntity>> = dao.people()

    /** A live person, or null once deleted. */
    fun person(id: String): Flow<PersonEntity?> = dao.person(id)

    fun giftIdeas(personId: String): Flow<List<GiftIdeaEntity>> = dao.giftIdeas(personId)

    suspend fun addPerson(name: String, relationship: String?, birthday: Birthday?): AddResult {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "Name must not be blank" }
        findByName(trimmed)?.let { return AddResult.AlreadyExists(it) }
        val now = clock()
        val person = PersonEntity(
            id = uuidV7(now),
            name = trimmed,
            nicknames = emptyList(),
            relationship = relationship.blankToNull(),
            birthdayMonth = birthday?.month,
            birthdayDay = birthday?.day,
            birthdayYear = birthday?.year,
            notes = null,
            rev = 0,
            createdAt = now,
            updatedAt = now,
            deletedAt = null,
            mergedInto = null,
            dirty = true,
            localVersion = 1,
        )
        dao.insertPerson(person)
        engine.requestSync()
        return AddResult.Added(person)
    }

    /**
     * Edits a live person. Every field is optional and **null keeps the current value**; an
     * empty value clears it (blank relationship or notes, an empty nickname list), and
     * [clearBirthday] removes the birthday. The name can't be cleared, and a name another live
     * person has is refused.
     */
    suspend fun updatePerson(
        id: String,
        name: String? = null,
        relationship: String? = null,
        birthday: Birthday? = null,
        nicknames: List<String>? = null,
        notes: String? = null,
        clearBirthday: Boolean = false,
    ): UpdateResult {
        val newName = name?.trim()
        require(newName == null || newName.isNotEmpty()) { "Name must not be blank" }
        if (newName != null) findByName(newName)?.takeIf { it.id != id }?.let { return UpdateResult.NameTaken }
        val updated = dao.editPerson(id, clock()) {
            val withBirthday = when {
                birthday != null -> it.copy(birthdayMonth = birthday.month, birthdayDay = birthday.day, birthdayYear = birthday.year)
                clearBirthday -> it.copy(birthdayMonth = null, birthdayDay = null, birthdayYear = null)
                else -> it
            }
            withBirthday.copy(
                name = newName ?: it.name,
                nicknames = nicknames?.map(String::trim)?.filter(String::isNotEmpty) ?: it.nicknames,
                relationship = if (relationship != null) relationship.blankToNull() else it.relationship,
                notes = if (notes != null) notes.blankToNull() else it.notes,
            )
        }
        if (!updated) return UpdateResult.NotFound
        engine.requestSync()
        return UpdateResult.Updated
    }

    /** Deletes the person like the server does: gift ideas deleted, facts unlinked (all dirty). */
    suspend fun deletePerson(id: String) {
        if (dao.deletePersonCascade(id, clock())) engine.requestSync()
    }

    /** Adds a gift idea for a live person (ignored if the person is unknown or deleted). */
    suspend fun addGiftIdea(personId: String, idea: String) {
        val trimmed = idea.trim()
        require(trimmed.isNotEmpty()) { "Gift idea must not be blank" }
        val person = dao.personRow(personId)
        if (person == null || person.deletedAt != null) return
        val now = clock()
        dao.insertGiftIdea(
            GiftIdeaEntity(
                id = uuidV7(now),
                personId = personId,
                idea = trimmed,
                notes = null,
                bought = false,
                rev = 0,
                createdAt = now,
                updatedAt = now,
                deletedAt = null,
                dirty = true,
                localVersion = 1,
            ),
        )
        engine.requestSync()
    }

    suspend fun setBought(id: String, bought: Boolean) {
        if (dao.setBought(id, bought, clock()) > 0) engine.requestSync()
    }

    suspend fun deleteGiftIdea(id: String) {
        if (dao.markGiftIdeaDeleted(id, clock()) > 0) engine.requestSync()
    }

    private suspend fun findByName(name: String): PersonEntity? {
        val key = personKey(name)
        return dao.livePeopleNow().firstOrNull { personKey(it.name) == key }
    }

    private fun String?.blankToNull(): String? = this?.trim()?.takeIf { it.isNotEmpty() }
}
