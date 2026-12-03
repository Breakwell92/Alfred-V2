package co.dbdigital.alfred.sms

/** One received text. [address] is the sender's number as the phone stored it. */
data class Sms(val address: String, val body: String, val dateMillis: Long, val read: Boolean)

interface SmsReader {
    /**
     * Inbox texts received at or after [sinceMillis], newest first, at most [limit]. Never marks anything read.
     * Throws [SecurityException] without READ_SMS.
     */
    suspend fun inbox(sinceMillis: Long, limit: Int): List<Sms>
}

sealed interface SendOutcome {
    /** Every part's sent broadcast reported success. */
    data object Sent : SendOutcome
    data class Failed(val reason: String) : SendOutcome
    /** Handed to the radio, but no sent broadcast arrived in time. */
    data object Unconfirmed : SendOutcome
    /** Android won't let Alfred send directly (permission missing or restricted). */
    data object NotAllowed : SendOutcome
}

interface SmsSender {
    suspend fun send(number: String, text: String): SendOutcome
}

const val SMS_BODY_MAX = 300

/** Cuts [body] to [max] characters (whitespace trimmed) and marks the cut with "…". */
fun trimBody(body: String, max: Int = SMS_BODY_MAX): String {
    val t = body.trim()
    return if (t.length <= max) t else t.take(max).trimEnd() + "…"
}

private val NUMBER_CHARS = Regex("[0-9+\\-()\\s]+")

/** Only digits, spaces, `+`, `-` and brackets, with at least three digits (short codes count). */
fun looksLikeNumber(s: String): Boolean {
    val t = s.trim()
    return t.matches(NUMBER_CHARS) && t.count { it.isDigit() } >= 3
}

/** The number to hand to the radio: digits, keeping one leading `+`. */
fun dialable(number: String): String {
    val t = number.trim()
    val digits = t.filter { it.isDigit() }
    return if (t.startsWith("+")) "+$digits" else digits
}
