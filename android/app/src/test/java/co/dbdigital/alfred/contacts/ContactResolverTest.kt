package co.dbdigital.alfred.contacts

import co.dbdigital.alfred.lists.PersonEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactResolverTest {
    private fun contact(name: String, vararg phones: PhoneNumber, emails: List<String> = emptyList()) =
        PhoneContact(name, phones.toList(), emails)

    private fun mobile(n: String) = PhoneNumber(n, true)
    private fun landline(n: String) = PhoneNumber(n, false)

    private fun person(name: String, relationship: String? = null, nicknames: List<String> = emptyList()) =
        PersonEntity(
            id = "id-$name", name = name, nicknames = nicknames, relationship = relationship,
            birthdayMonth = null, birthdayDay = null, birthdayYear = null, notes = null,
            rev = 1, createdAt = 1, updatedAt = 1, deletedAt = null, mergedInto = null,
        )

    private val kateSmith = contact("Kate Smith", mobile("07700 900123"))
    private val kateJones = contact("Kate Jones", mobile("07700 900456"))
    private val sam = contact("Sam Patel", mobile("07700 900789"))

    @Test fun exactNameWins() {
        val r = resolveContact("  kate SMITH ", listOf(kateSmith, kateJones), emptyList())
        assertEquals(ContactMatch.One(kateSmith), r)
    }

    @Test fun uniqueFirstName() {
        assertEquals(ContactMatch.One(sam), resolveContact("sam", listOf(kateSmith, sam), emptyList()))
    }

    @Test fun ambiguousFirstNameIsMany() {
        val r = resolveContact("Kate", listOf(kateSmith, kateJones, sam), emptyList())
        assertEquals(ContactMatch.Many(listOf("Kate Smith", "Kate Jones")), r)
    }

    @Test fun myMumViaPeople() {
        val rachel = contact("Rachel Breakwell", mobile("07700 900111"))
        val r = resolveContact("my mum", listOf(sam, rachel), listOf(person("Rachel", relationship = "mother"), person("Sam", "friend")))
        assertEquals(ContactMatch.One(rachel), r)
    }

    @Test fun relationshipAliases() {
        val rachel = contact("Rachel Breakwell", mobile("07700 900111"))
        val pete = contact("Pete Breakwell", mobile("07700 900222"))
        assertEquals(ContactMatch.One(rachel), resolveContact("my mother", listOf(rachel, pete), listOf(person("Rachel", "mum"))))
        assertEquals(ContactMatch.One(pete), resolveContact("my dad", listOf(rachel, pete), listOf(person("Pete", "father"))))
        assertEquals(ContactMatch.None, resolveContact("my dad", listOf(rachel, pete), listOf(person("Rachel", "mum"))))
    }

    @Test fun differingRoutesAreMany() {
        val kate = contact("Kate Smith", mobile("07700 900123"))
        val katherine = contact("Katherine Jones", mobile("07700 900999"))
        val r = resolveContact("Kate", listOf(kate, katherine), listOf(person("Katherine Jones", nicknames = listOf("Kate"))))
        assertEquals(ContactMatch.Many(listOf("Kate Smith", "Katherine Jones")), r)
    }

    @Test fun sameContactByBothRoutesIsOne() {
        val kate = contact("Kate Smith", mobile("07700 900123"))
        val r = resolveContact("Kate", listOf(kate), listOf(person("Kate Smith", nicknames = listOf("Kate"))))
        assertEquals(ContactMatch.One(kate), r)
    }

    @Test fun nicknameViaPeople() {
        val rachel = contact("Rachel Breakwell", mobile("07700 900111"))
        val r = resolveContact("Mum", listOf(rachel), listOf(person("Rachel", "mother", nicknames = listOf("Mum"))))
        assertEquals(ContactMatch.One(rachel), r)
    }

    @Test fun personWithAmbiguousContactIsMany() {
        val a = contact("Rachel Breakwell", mobile("07700 900111"))
        val b = contact("Rachel Green", mobile("07700 900222"))
        val r = resolveContact("my mother", listOf(a, b), listOf(person("Rachel", "mother")))
        assertEquals(ContactMatch.Many(listOf("Rachel Breakwell", "Rachel Green")), r)
    }

    @Test fun noneWhenMissing() {
        assertEquals(ContactMatch.None, resolveContact("Zoe", listOf(kateSmith), emptyList()))
        assertEquals(ContactMatch.None, resolveContact("  ", listOf(kateSmith), emptyList()))
    }

    @Test fun pickSingleMobile() {
        val c = contact("A", landline("01632 960001"), mobile("07700 900123"))
        assertEquals(mobile("07700 900123"), pickNumber(c))
        assertEquals(landline("01632 960001"), pickNumber(contact("B", landline("01632 960001"))))
        // The same mobile saved twice is still one number.
        assertEquals(mobile("07700 900123"), pickNumber(contact("C", mobile("07700 900123"), mobile("+447700900123"))))
    }

    @Test fun severalMobilesIsNull() {
        assertNull(pickNumber(contact("A", mobile("07700 900123"), mobile("07700 900456"))))
        assertNull(pickNumber(contact("B", landline("01632 960001"), landline("01632 960002"))))
        assertNull(pickNumber(contact("C")))
    }

    @Test fun numbersMatchAcrossFormats() {
        assertTrue(sameNumber("07700 900123", "+447700900123"))
        assertTrue(sameNumber("447700900123", "07700-900-123"))
        assertFalse(sameNumber("07700 900123", "07700 900124"))
        assertEquals("447700900123".takeLast(10), normaliseNumber("+44 7700 900123"))
        // Short codes compare on every digit.
        assertTrue(sameNumber("116 123", "116123"))
        assertFalse(sameNumber("116123", "16123"))
        assertFalse(sameNumber("", ""))
    }
}
