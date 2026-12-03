package co.dbdigital.alfred.contacts

import co.dbdigital.alfred.lists.PeopleDao
import co.dbdigital.alfred.lists.PersonEntity
import co.dbdigital.alfred.memory.matchPerson
import co.dbdigital.alfred.people.personKey
import javax.inject.Inject

data class PhoneNumber(val number: String, val isMobile: Boolean)

data class PhoneContact(val name: String, val phones: List<PhoneNumber>, val emails: List<String>)

const val CONTACTS_PERMISSION_MESSAGE = "I don't have permission to read your contacts. Open the Alfred app to allow it."

interface ContactsReader {
    /** Every contact on the phone. Throws [SecurityException] without READ_CONTACTS, so "no access" isn't "not found". */
    suspend fun all(): List<PhoneContact>
}

/** The live People rows (M3), so contact lookup can follow "my mum" or a nickname. */
fun interface LivePeople {
    suspend fun livePeople(): List<PersonEntity>
}

class DaoLivePeople @Inject constructor(private val dao: PeopleDao) : LivePeople {
    override suspend fun livePeople(): List<PersonEntity> = dao.livePeopleNow()
}

sealed interface ContactMatch {
    data class One(val contact: PhoneContact) : ContactMatch
    data class Many(val names: List<String>) : ContactMatch
    data object None : ContactMatch
}

/**
 * Finds the one contact [query] means. Two routes: the contact's own name (exact full name, then a
 * first name only one contact has) and People ("my mum" by relationship, or a nickname) leading to that
 * person's name. If both routes find a contact and they differ, or either finds several, the answer is
 * [ContactMatch.Many]; nothing is ever guessed.
 */
fun resolveContact(query: String, contacts: List<PhoneContact>, people: List<PersonEntity>): ContactMatch {
    val q = query.trim()
    if (q.isEmpty()) return ContactMatch.None
    return combine(matchByName(q, contacts), matchViaPeople(q, contacts, people))
}

private fun combine(a: ContactMatch, b: ContactMatch): ContactMatch = when {
    a == ContactMatch.None -> b
    b == ContactMatch.None -> a
    a is ContactMatch.One && b is ContactMatch.One && a.contact == b.contact -> a
    else -> ContactMatch.Many((namesOf(a) + namesOf(b)).distinct())
}

private fun namesOf(m: ContactMatch): List<String> = when (m) {
    is ContactMatch.One -> listOf(m.contact.name)
    is ContactMatch.Many -> m.names
    ContactMatch.None -> emptyList()
}

private fun matchViaPeople(q: String, contacts: List<PhoneContact>, people: List<PersonEntity>): ContactMatch {
    val matched: List<PersonEntity> = matchPerson(q, people)?.let { id -> people.filter { it.id == id } }
        ?: relationshipMatches(q, people)
    return matched.map { matchByName(it.name.trim(), contacts) }.fold(ContactMatch.None as ContactMatch, ::combine)
}

private val RELATIONSHIP_GROUPS = listOf(
    setOf("mum", "mom", "mam", "mummy", "mother"),
    setOf("dad", "daddy", "father"),
    setOf("nan", "nana", "gran", "granny", "grandma", "grandmother"),
    setOf("grandad", "grandpa", "grandfather"),
)

private fun relationshipMatches(q: String, people: List<PersonEntity>): List<PersonEntity> {
    val key = personKey(q)
    if (!key.startsWith("my ")) return emptyList()
    val word = key.removePrefix("my ")
    val group = RELATIONSHIP_GROUPS.firstOrNull { word in it } ?: setOf(word)
    return people.filter { p -> p.relationship?.let(::personKey) in group }
}

private fun matchByName(name: String, contacts: List<PhoneContact>): ContactMatch {
    val exact = contacts.filter { it.name.trim().equals(name, ignoreCase = true) }
    if (exact.isNotEmpty()) return oneOrMany(exact)
    val first = contacts.filter { firstWord(it.name).equals(name, ignoreCase = true) }
    if (first.isNotEmpty()) return oneOrMany(first)
    return ContactMatch.None
}

private fun firstWord(name: String) = name.trim().split(Regex("\\s+")).first()

private fun oneOrMany(found: List<PhoneContact>): ContactMatch {
    val distinct = found.distinct()
    return if (distinct.size == 1) ContactMatch.One(distinct.single()) else ContactMatch.Many(distinct.map { it.name })
}

/** The one number to text: the single mobile, else the only number, else null (several: ask). */
fun pickNumber(contact: PhoneContact): PhoneNumber? {
    val phones = contact.phones.distinctBy { normaliseNumber(it.number) }
    return phones.filter { it.isMobile }.singleOrNull() ?: phones.singleOrNull()
}

/** Digits only; UK `07…`, `+447…` and `447…` all reduce to their last 10 digits. Short codes keep every digit. */
fun normaliseNumber(n: String): String {
    val digits = n.filter { it.isDigit() }
    return if (digits.length >= 10) digits.takeLast(10) else digits
}

fun sameNumber(a: String, b: String): Boolean {
    val x = normaliseNumber(a)
    return x.isNotEmpty() && x == normaliseNumber(b)
}
