package co.dbdigital.alfred.tools.local.sms

import co.dbdigital.alfred.contacts.ContactsReader
import co.dbdigital.alfred.contacts.LivePeople
import co.dbdigital.alfred.contacts.PhoneContact
import co.dbdigital.alfred.contacts.PhoneNumber
import co.dbdigital.alfred.lists.PersonEntity
import co.dbdigital.alfred.sms.Sms
import co.dbdigital.alfred.sms.SmsReader
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class ReadTextsToolTest {
    private val now: Instant = Instant.parse("2026-12-03T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneId.of("Europe/London"))

    private class FakeReader(val texts: List<Sms>, val throws: Boolean = false) : SmsReader {
        var since: Long? = null
        override suspend fun inbox(sinceMillis: Long, limit: Int): List<Sms> {
            if (throws) throw SecurityException("no")
            since = sinceMillis
            return texts.filter { it.dateMillis >= sinceMillis }.sortedByDescending { it.dateMillis }.take(limit)
        }
    }

    private class Contacts(val list: List<PhoneContact>, val denied: Boolean = false) : ContactsReader {
        override suspend fun all(): List<PhoneContact> = if (denied) throw SecurityException("no contacts") else list
    }

    private object NoPeople : LivePeople {
        override suspend fun livePeople(): List<PersonEntity> = emptyList()
    }

    private val kate = PhoneContact("Kate Smith", listOf(PhoneNumber("07700 900123", true), PhoneNumber("01632 960002", false)), emptyList())
    private val kateJones = PhoneContact("Kate Jones", listOf(PhoneNumber("07700 900456", true)), emptyList())

    private fun minutesAgo(m: Long) = now.minus(Duration.ofMinutes(m)).toEpochMilli()

    private fun tool(reader: SmsReader, contacts: List<PhoneContact> = listOf(kate, kateJones)) =
        ReadTextsTool(reader, Contacts(contacts), NoPeople, clock)

    private fun args(from: String? = null, unreadOnly: Boolean? = null): JsonObject = buildJsonObject {
        if (from != null) put("from", from)
        if (unreadOnly != null) put("unread_only", unreadOnly)
    }

    private fun lines(r: co.dbdigital.alfred.tools.ToolResult) = r.content.single().lines()

    @Test fun readsUnreadNewestFirstWithNames() = runBlocking {
        // 12 unread texts from Kate (stored as +44, so the contact's 07… must match), oldest first, plus one read.
        val texts = (1..12).map { i -> Sms("+447700900123", "message $i", minutesAgo(100L - i), read = false) } +
            Sms("+447700900123", "already read", minutesAgo(1), read = true)
        val r = tool(FakeReader(texts)).call(args(unreadOnly = true))
        assertFalse(r.isError)
        val out = lines(r)
        assertEquals(10, out.size)
        assertTrue(out.first(), out.first().startsWith("Kate Smith"))
        assertTrue(out.first(), out.first().endsWith("message 12"))
        assertTrue(out.last(), out.last().endsWith("message 3"))
        assertTrue(out.none { it.contains("already read") })
        assertTrue(out.none { it.contains("+447700900123") })
    }

    @Test fun formatsNameTimeAndText() = runBlocking {
        // 11:55 UTC on 3 Dec is 11:55 in London (GMT).
        val r = tool(FakeReader(listOf(Sms("07700900456", "On my way", minutesAgo(5), read = false)))).call(args())
        assertEquals(listOf("Kate Jones (Thu 3 Dec 11:55, unread): On my way"), r.content)
    }

    @Test fun unknownSenderShowsNumber() = runBlocking {
        val r = tool(FakeReader(listOf(Sms("+447700900999", "Your parcel is here", minutesAgo(5), read = true)))).call(args())
        assertEquals(listOf("unknown sender +447700900999 (Thu 3 Dec 11:55): Your parcel is here"), r.content)
    }

    @Test fun alphanumericSenderIsMarkedUnknown() = runBlocking {
        // A sender ID can be any text, including a contact's name, so a non-contact is always labelled.
        val r = tool(FakeReader(listOf(Sms("Kate Smith", "Click this link", minutesAgo(5), read = false)))).call(args())
        assertEquals(listOf("unknown sender Kate Smith (Thu 3 Dec 11:55, unread): Click this link"), r.content)
    }

    @Test fun withoutContactsPermissionFromSaysSo() = runBlocking {
        val r = ReadTextsTool(FakeReader(emptyList()), Contacts(emptyList(), denied = true), NoPeople, clock)
            .call(args(from = "Kate"))
        assertTrue(r.isError)
        assertEquals(listOf("I don't have permission to read your contacts. Open the Alfred app to allow it."), r.content)
    }

    @Test fun withoutContactsPermissionStillReadsByNumber() = runBlocking {
        val texts = listOf(Sms("+447700900123", "hi", minutesAgo(5), read = true))
        val r = ReadTextsTool(FakeReader(texts), Contacts(emptyList(), denied = true), NoPeople, clock).call(args())
        assertFalse(r.isError)
        assertEquals(listOf("unknown sender +447700900123 (Thu 3 Dec 11:55): hi"), r.content)
    }

    @Test fun descriptionSaysSmsOnly() {
        val d = tool(FakeReader(emptyList())).definition.description
        assertTrue(d, d.contains("SMS only"))
        assertTrue(d, d.contains("RCS"))
    }

    @Test fun fromFiltersByContactNumbers() = runBlocking {
        val texts = listOf(
            Sms("+447700900123", "from Kate's mobile", minutesAgo(1), read = true),
            Sms("01632960002", "from Kate's landline", minutesAgo(2), read = true),
            Sms("+447700900456", "from the other Kate", minutesAgo(3), read = true),
            Sms("60060", "short code", minutesAgo(4), read = true),
        )
        val r = tool(FakeReader(texts)).call(args(from = "Kate Smith"))
        val out = lines(r)
        assertEquals(2, out.size)
        assertTrue(out[0].endsWith("from Kate's mobile"))
        assertTrue(out[1].endsWith("from Kate's landline"))
    }

    @Test fun fromAmbiguousOrUnknownIsError() = runBlocking {
        val reader = FakeReader(emptyList())
        val many = tool(reader).call(args(from = "Kate"))
        assertTrue(many.isError)
        assertEquals(listOf("I've got Kate Smith and Kate Jones. Which one?"), many.content)
        val none = tool(reader).call(args(from = "Zoe"))
        assertTrue(none.isError)
        assertEquals(listOf("I can't find Zoe in your contacts."), none.content)
    }

    @Test fun bodiesTrimmed() = runBlocking {
        val long = "a".repeat(500)
        val r = tool(FakeReader(listOf(Sms("60060", long, minutesAgo(5), read = true)))).call(args())
        val text = r.content.single().substringAfter("): ")
        assertEquals("a".repeat(300) + "…", text)
        val exact = tool(FakeReader(listOf(Sms("60060", "b".repeat(300), minutesAgo(5), read = true)))).call(args())
        assertEquals("b".repeat(300), exact.content.single().substringAfter("): "))
    }

    @Test fun defaultsToSevenDays() = runBlocking {
        val reader = FakeReader(listOf(Sms("60060", "old", now.minus(Duration.ofDays(8)).toEpochMilli(), read = false)))
        val r = tool(reader).call(args())
        assertEquals(now.minus(Duration.ofDays(7)).toEpochMilli(), reader.since)
        assertFalse(r.isError)
        assertEquals(listOf("No SMS texts in the last 7 days."), r.content)
    }

    @Test fun noUnreadTexts() = runBlocking {
        val r = tool(FakeReader(listOf(Sms("60060", "seen", minutesAgo(5), read = true)))).call(args(unreadOnly = true))
        assertEquals(listOf("No unread SMS texts in the last 7 days."), r.content)
    }

    @Test fun noPermissionIsError() = runBlocking {
        val r = tool(FakeReader(emptyList(), throws = true)).call(args())
        assertTrue(r.isError)
        assertEquals(listOf("I don't have permission to read texts. Open the Alfred app to allow it."), r.content)
    }

    @Test fun badArgumentTypesAreErrors() = runBlocking {
        val reader = FakeReader(emptyList())
        assertTrue(tool(reader).call(buildJsonObject { put("unread_only", "yes") }).isError)
        assertTrue(tool(reader).call(buildJsonObject { put("from", 3) }).isError)
    }
}
