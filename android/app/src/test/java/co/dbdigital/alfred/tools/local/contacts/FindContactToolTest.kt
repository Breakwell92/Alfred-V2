package co.dbdigital.alfred.tools.local.contacts

import co.dbdigital.alfred.contacts.ContactsReader
import co.dbdigital.alfred.contacts.LivePeople
import co.dbdigital.alfred.contacts.PhoneContact
import co.dbdigital.alfred.contacts.PhoneNumber
import co.dbdigital.alfred.lists.PersonEntity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FindContactToolTest {
    private class Reader(val list: List<PhoneContact>, val denied: Boolean = false) : ContactsReader {
        override suspend fun all(): List<PhoneContact> = if (denied) throw SecurityException("no contacts") else list
    }

    private object NoPeople : LivePeople {
        override suspend fun livePeople(): List<PersonEntity> = emptyList()
    }

    private val contacts = listOf(
        PhoneContact("Kate Smith", listOf(PhoneNumber("07700 900123", true)), listOf("kate@example.com")),
        PhoneContact("Kate Jones", listOf(PhoneNumber("07700 900456", true)), emptyList()),
        PhoneContact("Sam Patel", listOf(PhoneNumber("01632 960001", false), PhoneNumber("07700 900789", true)), emptyList()),
        PhoneContact("Ann Lee", emptyList(), listOf("ann@example.com")),
    )

    private val tool = FindContactTool(Reader(contacts), NoPeople)
    private fun args(name: String?) = buildJsonObject { if (name != null) put("name", name) }

    @Test fun findContactFormatsAndErrors() = runBlocking {
        assertEquals(listOf("Kate Smith: mobile 07700 900123; email kate@example.com"), tool.call(args("Kate Smith")).content)
        assertEquals(listOf("Sam Patel: phone 01632 960001, mobile 07700 900789"), tool.call(args("Sam")).content)
        assertEquals(listOf("Ann Lee: email ann@example.com"), tool.call(args("Ann")).content)

        val many = tool.call(args("Kate"))
        assertTrue(many.isError)
        assertEquals(listOf("I've got Kate Smith and Kate Jones. Which one?"), many.content)

        val none = tool.call(args("Zoe"))
        assertTrue(none.isError)
        assertEquals(listOf("I can't find Zoe in your contacts."), none.content)

        assertTrue(tool.call(args(null)).isError)
        assertFalse(tool.call(args("Sam")).isError)
    }

    @Test fun threeAmbiguousNamesReadAsList() = runBlocking {
        val three = listOf("Kate A", "Kate B", "Kate C").map { PhoneContact(it, emptyList(), emptyList()) }
        val t = FindContactTool(Reader(three), NoPeople)
        assertEquals(listOf("I've got Kate A, Kate B and Kate C. Which one?"), t.call(args("Kate")).content)
    }

    @Test fun missingPermissionMeansEmptyReaderSoNotFound() = runBlocking {
        val t = FindContactTool(Reader(emptyList()), NoPeople)
        assertEquals(listOf("I can't find Kate in your contacts."), t.call(args("Kate")).content)
    }

    @Test fun withoutContactsPermissionSaysSo() = runBlocking {
        val r = FindContactTool(Reader(emptyList(), denied = true), NoPeople).call(args("Kate"))
        assertTrue(r.isError)
        assertEquals(listOf("I don't have permission to read your contacts. Open the Alfred app to allow it."), r.content)
    }
}
