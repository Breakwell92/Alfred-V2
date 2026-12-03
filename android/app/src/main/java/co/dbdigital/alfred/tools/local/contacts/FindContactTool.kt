package co.dbdigital.alfred.tools.local.contacts

import co.dbdigital.alfred.contacts.CONTACTS_PERMISSION_MESSAGE
import co.dbdigital.alfred.contacts.ContactMatch
import co.dbdigital.alfred.contacts.ContactsReader
import co.dbdigital.alfred.contacts.LivePeople
import co.dbdigital.alfred.contacts.PhoneContact
import co.dbdigital.alfred.contacts.resolveContact
import co.dbdigital.alfred.tools.LocalTool
import co.dbdigital.alfred.tools.ToolDefinition
import co.dbdigital.alfred.tools.ToolResult
import co.dbdigital.alfred.tools.local.calendar.errorResult
import co.dbdigital.alfred.tools.local.calendar.requiredString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject

class FindContactTool @Inject constructor(
    private val reader: ContactsReader,
    private val people: LivePeople,
) : LocalTool {
    override val definition = ToolDefinition(
        name = "find_contact",
        description = "Look up a person in the phone's contacts by name, nickname or relationship " +
            "(\"Kate\", \"my mum\"). Returns their phone numbers and email addresses, or says if the name " +
            "is ambiguous or missing.",
        inputSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("name") {
                    put("type", "string")
                    put("description", "Who to find, as Dan said it.")
                }
            }
            put("required", JsonArray(listOf(JsonPrimitive("name"))))
        },
    )

    override suspend fun call(args: JsonObject): ToolResult {
        val name = requiredString(args, "name").getOrElse { return errorResult(it.message ?: "name is required") }
        val all = try {
            reader.all()
        } catch (e: SecurityException) {
            return errorResult(CONTACTS_PERMISSION_MESSAGE)
        }
        return when (val m = resolveContact(name, all, people.livePeople())) {
            is ContactMatch.One -> ToolResult(listOf(describe(m.contact)))
            is ContactMatch.Many -> errorResult("I've got ${joinNames(m.names)}. Which one?")
            ContactMatch.None -> errorResult("I can't find ${name.trim()} in your contacts.")
        }
    }

    private fun describe(c: PhoneContact): String {
        val parts = mutableListOf<String>()
        if (c.phones.isNotEmpty()) {
            parts += c.phones.joinToString(", ") { (if (it.isMobile) "mobile " else "phone ") + it.number }
        }
        if (c.emails.isNotEmpty()) parts += "email " + c.emails.joinToString(", ")
        return "${c.name}: " + if (parts.isEmpty()) "no number or email." else parts.joinToString("; ")
    }

    private fun joinNames(names: List<String>) =
        if (names.size <= 1) names.joinToString("") else names.dropLast(1).joinToString(", ") + " and " + names.last()
}
