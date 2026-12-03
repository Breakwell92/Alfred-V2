package co.dbdigital.alfred.tools.local.sms

import android.content.Intent
import androidx.core.net.toUri
import co.dbdigital.alfred.assistant.ActivityStarter
import co.dbdigital.alfred.contacts.CONTACTS_PERMISSION_MESSAGE
import co.dbdigital.alfred.contacts.ContactMatch
import co.dbdigital.alfred.contacts.ContactsReader
import co.dbdigital.alfred.contacts.LivePeople
import co.dbdigital.alfred.contacts.normaliseNumber
import co.dbdigital.alfred.contacts.pickNumber
import co.dbdigital.alfred.contacts.resolveContact
import co.dbdigital.alfred.sms.SendOutcome
import co.dbdigital.alfred.sms.SmsSender
import co.dbdigital.alfred.sms.dialable
import co.dbdigital.alfred.sms.looksLikeNumber
import co.dbdigital.alfred.tools.ConfirmableTool
import co.dbdigital.alfred.tools.Draft
import co.dbdigital.alfred.tools.Prepared
import co.dbdigital.alfred.tools.READ_BACK_QUESTION
import co.dbdigital.alfred.tools.ToolDefinition
import co.dbdigital.alfred.tools.ToolResult
import co.dbdigital.alfred.tools.local.calendar.errorResult
import co.dbdigital.alfred.tools.local.calendar.requiredString
import co.dbdigital.alfred.tools.withStop
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject

/** Opens the SMS app on a new message to [number] with [text] filled in. */
fun smsComposeIntent(number: String, text: String): Intent =
    Intent(Intent.ACTION_SENDTO, "smsto:$number".toUri())
        .putExtra("sms_body", text)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

/**
 * Sends a text after Dan hears the read-back and says yes. [prepare] resolves `to` once (contact name,
 * "my mum" or a raw number); [call] sends to the resolved `to` exactly and never looks the name up again.
 */
class SendTextTool internal constructor(
    private val sender: SmsSender,
    private val contacts: ContactsReader,
    private val people: LivePeople,
    private val starter: ActivityStarter,
    private val composeIntent: (String, String) -> Intent,
) : ConfirmableTool {
    @Inject constructor(sender: SmsSender, contacts: ContactsReader, people: LivePeople, starter: ActivityStarter) :
        this(sender, contacts, people, starter, ::smsComposeIntent)

    override val definition = ToolDefinition(
        name = "send_text",
        description = "Send a text message (SMS) from the phone. `to` is a contact name, nickname, " +
            "relationship (\"my sister\") or a phone number (short codes too). Alfred reads the message back " +
            "and only sends it if Dan says yes. Only use this when Dan asked to send a text.",
        inputSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("to") {
                    put("type", "string")
                    put("description", "Who to text: a contact name, \"my mum\", or a number.")
                }
                putJsonObject("message") {
                    put("type", "string")
                    put("description", "The exact text to send.")
                }
            }
            put("required", JsonArray(listOf(JsonPrimitive("to"), JsonPrimitive("message"))))
        },
        requiresConfirmation = true,
    )

    override suspend fun prepare(args: JsonObject): Prepared {
        val to = requiredString(args, "to").getOrElse { return Prepared.Refused(it.message ?: "to is required") }
        val message = requiredString(args, "message").getOrElse { return Prepared.Refused(it.message ?: "message is required") }

        if (looksLikeNumber(to)) {
            val given = to.trim().replace(Regex("\\s+"), " ")
            return ready(recipient = given, number = dialable(to), message = message)
        }
        val all = try {
            contacts.all()
        } catch (e: SecurityException) {
            return Prepared.Refused(CONTACTS_PERMISSION_MESSAGE)
        }
        val contact = when (val m = resolveContact(to, all, people.livePeople())) {
            is ContactMatch.One -> m.contact
            is ContactMatch.Many -> return Prepared.Refused(whichOne(m.names))
            ContactMatch.None -> return Prepared.Refused(notFound(to))
        }
        if (contact.phones.isEmpty()) return Prepared.Refused("${contact.name} has no phone number in your contacts.")
        val number = pickNumber(contact) ?: run {
            val mobiles = contact.phones.filter { it.isMobile }.ifEmpty { contact.phones }
                .distinctBy { normaliseNumber(it.number) }.map { it.number }
            val kind = if (contact.phones.any { it.isMobile }) "mobile number" else "number"
            return Prepared.Refused("${contact.name} has more than one $kind: ${joinAnd(mobiles)}. Which one?")
        }
        val label = if (number.isMobile) "mobile" else "phone"
        return ready("${contact.name}, $label", dialable(number.number), message)
    }

    /** The read-back names the recipient in full ("Kate Smith, mobile" or the number as given). */
    private fun ready(recipient: String, number: String, message: String): Prepared {
        val draft = Draft("Text", recipient, null, message, "Text $recipient: ${withStop(message)} $READ_BACK_QUESTION")
        val resolved = buildJsonObject {
            put("to", number)
            put("message", message)
        }
        return Prepared.Ready(draft, resolved)
    }

    override suspend fun call(args: JsonObject): ToolResult {
        val number = requiredString(args, "to").getOrElse { return errorResult(it.message ?: "to is required") }
        val message = requiredString(args, "message").getOrElse { return errorResult(it.message ?: "message is required") }
        return when (val outcome = sender.send(number, message)) {
            SendOutcome.Sent -> ToolResult(listOf("Sent."))
            is SendOutcome.Failed -> errorResult("It didn't send: ${outcome.reason}.")
            SendOutcome.Unconfirmed -> ToolResult(listOf("I sent it but couldn't confirm it went."))
            SendOutcome.NotAllowed ->
                if (starter.start(composeIntent(number, message))) {
                    ToolResult(listOf("I couldn't send it directly, so I've opened Messages with it filled in. Tap send."))
                } else {
                    errorResult("I couldn't send it, and couldn't open Messages.")
                }
        }
    }

    private fun joinAnd(items: List<String>) =
        if (items.size <= 1) items.joinToString("") else items.dropLast(1).joinToString(", ") + " and " + items.last()
}
