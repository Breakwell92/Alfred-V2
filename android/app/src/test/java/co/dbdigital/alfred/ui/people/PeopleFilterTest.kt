package co.dbdigital.alfred.ui.people

import co.dbdigital.alfred.lists.PersonEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class PeopleFilterTest {
    private fun person(name: String, nicknames: List<String> = emptyList()) = PersonEntity(
        id = name, name = name, nicknames = nicknames, relationship = null,
        birthdayMonth = null, birthdayDay = null, birthdayYear = null, notes = null,
        rev = 0, createdAt = 0, updatedAt = 0, deletedAt = null, mergedInto = null,
    )

    private val mum = person("Mum")
    private val nan = person("Nan", listOf("Nana", "Granny"))
    private val kate = person("Kate")
    private val everyone = listOf(mum, nan, kate)

    @Test fun matchesNameIgnoringCase() {
        assertEquals(listOf(mum), filterPeople(everyone, "mu"))
    }

    @Test fun matchesNickname() {
        assertEquals(listOf(nan), filterPeople(everyone, "Nana"))
        assertEquals(listOf(nan), filterPeople(everyone, "grann"))
    }

    @Test fun blankQueryReturnsEveryone() {
        assertEquals(everyone, filterPeople(everyone, ""))
        assertEquals(everyone, filterPeople(everyone, "   "))
    }

    @Test fun noMatchReturnsNobody() {
        assertEquals(emptyList<PersonEntity>(), filterPeople(everyone, "zzz"))
    }

    @Test fun birthdayLineUsesShortDayAndMonth() {
        assertEquals("Birthday · Fri 11 Dec", birthdayLine(java.time.LocalDate.of(2026, 12, 11)))
        assertEquals("Birthday · Tue 1 Sep", birthdayLine(java.time.LocalDate.of(2026, 9, 1)))
    }
}
