package co.dbdigital.alfred.tools.local.sms

import android.app.Application
import android.content.Intent
import co.dbdigital.alfred.assistant.ActivityStarter
import co.dbdigital.alfred.contacts.ContactsReader
import co.dbdigital.alfred.contacts.LivePeople
import co.dbdigital.alfred.contacts.PhoneContact
import co.dbdigital.alfred.contacts.PhoneNumber
import co.dbdigital.alfred.lists.PersonEntity
import co.dbdigital.alfred.sms.SendOutcome
import co.dbdigital.alfred.sms.SmsSender
import co.dbdigital.alfred.tools.Draft
import co.dbdigital.alfred.tools.Prepared
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SendTextToolTest {
    private class FakeSender(val outcome: SendOutcome) : SmsSender {
        val sent = mutableListOf<Pair<String, String>>()
        override suspend fun send(number: String, text: String): SendOutcome {
            sent += number to text
            return outcome
        }
    }

    private class FakeStarter(val result: Boolean = true) : ActivityStarter {
        val started = mutableListOf<Intent>()
        override fun start(intent: Intent): Boolean {
            started += intent
            return result
        }
    }

    private class Contacts(val list: List<PhoneContact>, val denied: Boolean = false) : ContactsReader {
        var reads = 0
        override suspend fun all(): List<PhoneContact> {
            reads++
            if (denied) throw SecurityException("no contacts")
            return list
        }
    }

    private class People(val list: List<PersonEntity>) : LivePeople {
        override suspend fun livePeople() = list
    }

    private val contacts = Contacts(
        listOf(
            PhoneContact("Kate Smith", listOf(PhoneNumber("01632 960002", false), PhoneNumber("07700 900123", true)), emptyList()),
            PhoneContact("Kate Jones", listOf(PhoneNumber("07700 900456", true)), emptyList()),
            PhoneContact("Sam Patel", listOf(PhoneNumber("07700 900111", true), PhoneNumber("07700 900222", true)), emptyList()),
            PhoneContact("Mary Breakwell", listOf(PhoneNumber("07700 900333", true)), emptyList()),
            PhoneContact("Ann Lee", emptyList(), listOf("ann@example.com")),
        ),
    )

    private val mum = PersonEntity(
        id = "p1", name = "Mary Breakwell", nicknames = emptyList(), relationship = "mum",
        birthdayMonth = null, birthdayDay = null, birthdayYear = null, notes = null,
        rev = 1, createdAt = 0, updatedAt = 0, deletedAt = null, mergedInto = null,
    )

    private fun tool(sender: SmsSender = FakeSender(SendOutcome.Sent), starter: ActivityStarter = FakeStarter()) =
        SendTextTool(sender, contacts, People(listOf(mum)), starter)

    private fun args(to: String?, message: String?): JsonObject = buildJsonObject {
        if (to != null) put("to", to)
        if (message != null) put("message", message)
    }

    private fun ready(p: Prepared): Prepared.Ready {
        assertTrue("expected Ready, got $p", p is Prepared.Ready)
        return p as Prepared.Ready
    }

    @Test fun definitionRequiresConfirmation() {
        assertTrue(tool().definition.requiresConfirmation)
        assertEquals("send_text", tool().definition.name)
    }

    @Test fun prepareResolvesNumber() = runBlocking {
        val r = ready(tool().prepare(args("Kate Smith", "Running late")))
        assertEquals(
            Draft("Text", "Kate Smith, mobile", null, "Running late", "Text Kate Smith, mobile: Running late. Shall I send that?"),
            r.draft,
        )
        assertEquals("07700900123", r.args["to"]!!.jsonPrimitive.content)
        assertEquals("Running late", r.args["message"]!!.jsonPrimitive.content)
    }

    @Test fun prepareFollowsPeopleRelationship() = runBlocking {
        val r = ready(tool().prepare(args("my mum", "Home soon!")))
        assertEquals("Mary Breakwell, mobile", r.draft.recipient)
        assertEquals("Text Mary Breakwell, mobile: Home soon! Shall I send that?", r.draft.readBack)
        assertEquals("07700900333", r.args["to"]!!.jsonPrimitive.content)
    }

    @Test fun prepareAmbiguousRefuses() = runBlocking {
        assertEquals(
            Prepared.Refused("I've got Kate Smith and Kate Jones. Which one?"),
            tool().prepare(args("Kate", "hi")),
        )
        assertEquals(Prepared.Refused("I can't find Zoe in your contacts."), tool().prepare(args("Zoe", "hi")))
    }

    @Test fun prepareSeveralMobilesAsksWhichNumber() = runBlocking {
        val p = tool().prepare(args("Sam", "hi"))
        assertTrue(p is Prepared.Refused)
        assertEquals(
            "Sam Patel has more than one mobile number: 07700 900111 and 07700 900222. Which one?",
            (p as Prepared.Refused).message,
        )
    }

    @Test fun prepareContactWithoutNumberRefuses() = runBlocking {
        assertEquals(Prepared.Refused("Ann Lee has no phone number in your contacts."), tool().prepare(args("Ann", "hi")))
    }

    @Test fun prepareRawNumberAccepted() = runBlocking {
        val short = ready(tool().prepare(args("60060", "STOP")))
        assertEquals("60060", short.args["to"]!!.jsonPrimitive.content)
        assertEquals("60060", short.draft.recipient)
        assertEquals("Text 60060: STOP. Shall I send that?", short.draft.readBack)

        val full = ready(tool().prepare(args("+44 (7700) 900-999", "hi")))
        assertEquals("+447700900999", full.args["to"]!!.jsonPrimitive.content)
        assertEquals("+44 (7700) 900-999", full.draft.recipient)
        assertEquals("Text +44 (7700) 900-999: hi. Shall I send that?", full.draft.readBack)
    }

    @Test fun rawNumberThatIsAContactStillReadsAsGiven() = runBlocking {
        val r = ready(tool().prepare(args("07700 900456", "hi")))
        assertEquals("07700900456", r.args["to"]!!.jsonPrimitive.content)
        assertEquals("07700 900456", r.draft.recipient)
    }

    @Test fun landlineReadsBackAsPhone() = runBlocking {
        val t = SendTextTool(
            FakeSender(SendOutcome.Sent),
            Contacts(listOf(PhoneContact("Bob Hall", listOf(PhoneNumber("01632 960009", false)), emptyList()))),
            People(emptyList()),
            FakeStarter(),
        )
        val r = ready(t.prepare(args("Bob", "hi")))
        assertEquals("Bob Hall, phone", r.draft.recipient)
        assertEquals("Text Bob Hall, phone: hi. Shall I send that?", r.draft.readBack)
    }

    @Test fun rawNumberWithTrunkZeroAfterCountryCode() = runBlocking {
        val r = ready(tool().prepare(args("+44 (0)7700 900123", "hi")))
        assertEquals("+447700900123", r.args["to"]!!.jsonPrimitive.content)
    }

    @Test fun contactNumberWithExtensionSendsToTheMainNumber() = runBlocking {
        val t = SendTextTool(
            FakeSender(SendOutcome.Sent),
            Contacts(listOf(PhoneContact("Office", listOf(PhoneNumber("01632 960009;12", false)), emptyList()))),
            People(emptyList()),
            FakeStarter(),
        )
        assertEquals("01632960009", ready(t.prepare(args("Office", "hi"))).args["to"]!!.jsonPrimitive.content)
    }

    @Test fun withoutContactsPermissionSaysSo() = runBlocking {
        val t = SendTextTool(FakeSender(SendOutcome.Sent), Contacts(emptyList(), denied = true), People(emptyList()), FakeStarter())
        assertEquals(
            Prepared.Refused("I don't have permission to read your contacts. Open the Alfred app to allow it."),
            t.prepare(args("Kate", "hi")),
        )
        // A raw number doesn't need contacts.
        assertEquals("07700900123", ready(t.prepare(args("07700 900123", "hi"))).args["to"]!!.jsonPrimitive.content)
    }

    @Test fun twoDigitsIsNotANumber() = runBlocking {
        assertEquals(Prepared.Refused("I can't find 12 in your contacts."), tool().prepare(args("12", "hi")))
    }

    @Test fun prepareNeedsToAndMessage() = runBlocking {
        assertTrue(tool().prepare(args(null, "hi")) is Prepared.Refused)
        assertTrue(tool().prepare(args("Kate Smith", null)) is Prepared.Refused)
        assertTrue(tool().prepare(args("Kate Smith", "   ")) is Prepared.Refused)
    }

    @Test fun sendUsesPreparedNumber() = runBlocking {
        val sender = FakeSender(SendOutcome.Sent)
        val t = tool(sender)
        val prepared = ready(t.prepare(args("Kate Smith", "Running late")))
        val readsAfterPrepare = contacts.reads
        val r = t.call(prepared.args)
        assertEquals(listOf("07700900123" to "Running late"), sender.sent)
        assertEquals("call must not look the name up again", readsAfterPrepare, contacts.reads)
        assertFalse(r.isError)
        assertEquals(listOf("Sent."), r.content)
    }

    @Test fun failedOutcome() = runBlocking {
        val r = tool(FakeSender(SendOutcome.Failed("no signal"))).call(args("07700900123", "hi"))
        assertTrue(r.isError)
        assertEquals(listOf("It didn't send: no signal."), r.content)
    }

    @Test fun unconfirmedOutcome() = runBlocking {
        val r = tool(FakeSender(SendOutcome.Unconfirmed)).call(args("07700900123", "hi"))
        assertFalse("not an error, so Claude doesn't send it twice", r.isError)
        assertEquals(listOf("I sent it but couldn't confirm it went."), r.content)
    }

    @Test fun notAllowedOpensMessagesFilledIn() = runBlocking {
        val starter = FakeStarter()
        val r = tool(FakeSender(SendOutcome.NotAllowed), starter).call(args("07700900123", "Running late"))
        assertFalse(r.isError)
        assertEquals(listOf("I couldn't send it directly, so I've opened Messages with it filled in. Tap send."), r.content)
        val intent = starter.started.single()
        assertEquals(Intent.ACTION_SENDTO, intent.action)
        assertEquals("smsto:07700900123", intent.data.toString())
        assertEquals("Running late", intent.getStringExtra("sms_body"))
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test fun notAllowedAndMessagesWontOpen() = runBlocking {
        val r = tool(FakeSender(SendOutcome.NotAllowed), FakeStarter(result = false)).call(args("07700900123", "hi"))
        assertTrue(r.isError)
        assertEquals(listOf("I couldn't send it, and couldn't open Messages."), r.content)
    }

    @Test fun callWithoutArgsSendsNothing() = runBlocking {
        val sender = FakeSender(SendOutcome.Sent)
        assertTrue(tool(sender).call(args(null, "hi")).isError)
        assertTrue(tool(sender).call(args("07700900123", null)).isError)
        assertNull(sender.sent.firstOrNull())
    }
}
