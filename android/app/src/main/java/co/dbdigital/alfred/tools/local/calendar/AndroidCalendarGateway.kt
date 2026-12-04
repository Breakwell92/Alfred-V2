package co.dbdigital.alfred.tools.local.calendar

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.CalendarContract
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import javax.inject.Inject

class AndroidCalendarGateway @Inject constructor(
    @ApplicationContext private val context: Context,
    private val clock: Clock,
) : CalendarGateway {

    override suspend fun calendars(): List<CalendarInfo> = withContext(Dispatchers.IO) {
        val out = mutableListOf<CalendarInfo>()
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
        )
        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI, projection,
            "${CalendarContract.Calendars.VISIBLE} = 1", null,
            CalendarContract.Calendars._ID,
        )?.use { c ->
            while (c.moveToNext()) {
                out += CalendarInfo(
                    id = c.getLong(0),
                    name = c.getString(1).orEmpty(),
                    accountName = c.getString(2).orEmpty(),
                    accountType = c.getString(3).orEmpty(),
                    writable = c.getInt(4) >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR,
                )
            }
        }
        out
    }

    override suspend fun instances(from: Instant, to: Instant): List<EventInstance> = withContext(Dispatchers.IO) {
        val zone = clock.zone
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, from.toEpochMilli())
            ContentUris.appendId(it, to.toEpochMilli())
        }.build()
        val projection = arrayOf(
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.DESCRIPTION,
        )
        val out = mutableListOf<EventInstance>()
        context.contentResolver.query(
            uri, projection,
            "${CalendarContract.Instances.VISIBLE} = 1", null,
            "${CalendarContract.Instances.BEGIN} ASC",
        )?.use { c ->
            while (c.moveToNext()) {
                val allDay = c.getInt(4) == 1
                val begin = c.getLong(1)
                val end = c.getLong(2)
                out += EventInstance(
                    id = c.getLong(5),
                    title = c.getString(0)?.takeIf { it.isNotBlank() } ?: "(no title)",
                    start = toZoned(begin, allDay, zone),
                    end = toZoned(end, allDay, zone),
                    location = c.getString(3),
                    description = c.getString(6),
                    allDay = allDay,
                )
            }
        }
        out
    }

    /** All-day instances are stored as UTC midnights; re-anchor them to the local day. */
    private fun toZoned(millis: Long, allDay: Boolean, zone: java.time.ZoneId): ZonedDateTime =
        if (allDay) {
            val d: LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
            d.atStartOfDay(zone)
        } else {
            Instant.ofEpochMilli(millis).atZone(zone)
        }

    override suspend fun insert(e: NewEvent): Long = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, e.calendarId)
            put(CalendarContract.Events.TITLE, e.title)
            put(CalendarContract.Events.DTSTART, e.start.toInstant().toEpochMilli())
            put(CalendarContract.Events.DTEND, e.end.toInstant().toEpochMilli())
            put(CalendarContract.Events.EVENT_TIMEZONE, e.start.zone.id)
            e.location?.let { put(CalendarContract.Events.EVENT_LOCATION, it) }
            e.notes?.let { put(CalendarContract.Events.DESCRIPTION, it) }
        }
        val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
            ?: throw IllegalStateException("Calendar insert returned no row")
        ContentUris.parseId(uri)
    }
}
