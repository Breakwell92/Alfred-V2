package co.dbdigital.alfred.tools.local.calendar

import java.time.Instant
import java.time.ZonedDateTime

data class CalendarInfo(
    val id: Long,
    val name: String,
    val accountName: String,
    val accountType: String,
    val writable: Boolean,
)

data class EventInstance(
    val id: Long,
    val title: String,
    val start: ZonedDateTime,
    val end: ZonedDateTime,
    val location: String?,
    val description: String?,
    val allDay: Boolean,
)

data class NewEvent(
    val calendarId: Long,
    val title: String,
    val start: ZonedDateTime,
    val end: ZonedDateTime,
    val location: String?,
    val notes: String?,
)

/** All methods may throw [SecurityException] when calendar permission is missing. */
interface CalendarGateway {
    suspend fun calendars(): List<CalendarInfo>
    suspend fun instances(from: Instant, to: Instant): List<EventInstance>
    suspend fun insert(e: NewEvent): Long
}
