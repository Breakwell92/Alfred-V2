package co.dbdigital.alfred.contacts

import co.dbdigital.alfred.lists.PeopleDao
import co.dbdigital.alfred.lists.PersonEntity
import co.dbdigital.alfred.memory.matchPerson
import javax.inject.Inject

data class PhoneNumber(val number: String, val isMobile: Boolean)

data class PhoneContact(val name: String, val phones: List<PhoneNumber>, val emails: List<String>)

interface ContactsReader {
    /** Every contact on the phone; empty when the contacts permission isn't granted. */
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
 * Finds the one contact [query] means: the exact full name, then a first name only one contact has,
 * then a People entry ("my mum", a nickname) and that person's name. More than one candidate is
 * [ContactMatch.Many]; nothing is ever guessed.
 */
fun resolveContact(query: String, contacts: List<PhoneContact>, people: List<PersonEntity>): ContactMatch {
    val q = query.trim()
    if (q.isEmpty()) return ContactMatch.None
    val direct = matchByName(q, contacts)
    if (direct != ContactMatch.None) return direct
    val personId = matchPerson(q, people) ?: return ContactMatch.None
    val person = people.firstOrNull { it.id == personId } ?: return ContactMatch.None
    return matchByName(person.name.trim(), contacts)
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
