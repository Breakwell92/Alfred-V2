package co.dbdigital.alfred.ui.home

import co.dbdigital.alfred.tools.local.calendar.EventInstance
import co.dbdigital.alfred.lists.PersonEntity
import co.dbdigital.alfred.reminders.nextBirthday
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Pure logic behind the Home screen: greeting, next-up event, today timeline, birthdays. */

enum class DayPart { MORNING, AFTERNOON, EVENING }

/** Morning 05:00-11:59, afternoon 12:00-17:59, otherwise evening. */
fun dayPart(time: LocalTime): DayPart = when (time.hour) {
    in 5..11 -> DayPart.MORNING
    in 12..17 -> DayPart.AFTERNOON
    else -> DayPart.EVENING
}

fun greeting(time: LocalTime, name: String?): String {
    val base = when (dayPart(time)) {
        DayPart.MORNING -> "Good morning"
        DayPart.AFTERNOON -> "Good afternoon"
        DayPart.EVENING -> "Good evening"
    }
    val trimmed = name?.trim().orEmpty()
    return if (trimmed.isEmpty()) base else "$base, $trimmed"
}

private val dateHeaderFormat = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.UK)
private val timeFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.UK)
private val reminderArgFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm", Locale.UK)
private val london: ZoneId = ZoneId.of("Europe/London")

fun dateHeader(date: LocalDate): String = date.format(dateHeaderFormat)

data class CalEvent(
    val id: Long,
    val title: String,
    val start: ZonedDateTime,
    val end: ZonedDateTime,
    val location: String?,
    val description: String?,
    val allDay: Boolean,
)

fun EventInstance.toCalEvent() = CalEvent(id, title, start, end, location, description, allDay)

/**
 * The first timed event that has not ended and starts before the end of tomorrow (in [now]'s
 * zone). A running event wins over a later one because it started earlier.
 */
fun nextUp(events: List<CalEvent>, now: ZonedDateTime): CalEvent? {
    val horizon = now.toLocalDate().plusDays(2).atStartOfDay(now.zone)
    return events
        .filter { !it.allDay && it.end.isAfter(now) && it.start.isBefore(horizon) }
        .minByOrNull { it.start }
}

fun countdownText(start: ZonedDateTime, now: ZonedDateTime): String {
    val localStart = start.withZoneSameInstant(now.zone)
    if (localStart.toLocalDate().isAfter(now.toLocalDate())) {
        return "Tomorrow ${localStart.format(timeFormat)}"
    }
    val minutes = Duration.between(now, start).toMinutes()
    if (minutes < 1) return "Now"
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h == 0L -> "in $m min"
        m == 0L -> "in $h h"
        else -> "in $h h $m min"
    }
}

private val videoLink = Regex(
    """https://(?:meet\.google\.com|[A-Za-z0-9.-]+\.zoom\.us|teams\.microsoft\.com|teams\.live\.com)(?:[/?#][^\s<>"']*)?""",
    RegexOption.IGNORE_CASE,
)

/** The first Meet, Zoom or Teams link in the location, then the description. */
fun findVideoLink(location: String?, description: String?): String? =
    listOfNotNull(location, description).firstNotNullOfOrNull { videoLink.find(it)?.value }

/** Five minutes before [start], or null when that moment has already passed. */
fun remindAt(start: ZonedDateTime, now: ZonedDateTime): ZonedDateTime? =
    start.minusMinutes(5).takeIf { it.isAfter(now) }

/** Local London wall-clock time, the format the reminder tool's `when` argument takes. */
fun reminderWhenArg(at: ZonedDateTime): String = at.withZoneSameInstant(london).format(reminderArgFormat)

enum class EntryState { PAST, CURRENT, UPCOMING }

sealed interface TodayEntry {
    val sortKey: ZonedDateTime

    data class Event(val event: CalEvent, val state: EntryState) : TodayEntry {
        override val sortKey: ZonedDateTime get() = event.start
    }

    data class Reminder(val id: String, val text: String, val at: ZonedDateTime, val state: EntryState) : TodayEntry {
        override val sortKey: ZonedDateTime get() = at
    }
}

data class ReminderInput(val id: String, val text: String, val at: ZonedDateTime)

/** Today's events and reminders merged by time, all-day events first. Callers pre-filter to today. */
fun todayTimeline(
    events: List<CalEvent>,
    reminders: List<ReminderInput>,
    now: ZonedDateTime,
): List<TodayEntry> {
    val allDay = events.filter { it.allDay }
        .sortedBy { it.start }
        .map { TodayEntry.Event(it, EntryState.CURRENT) }
    val timed = events.filter { !it.allDay }.map {
        val state = when {
            !it.end.isAfter(now) -> EntryState.PAST
            !it.start.isAfter(now) -> EntryState.CURRENT
            else -> EntryState.UPCOMING
        }
        TodayEntry.Event(it, state)
    }
    val reminderEntries = reminders.map {
        TodayEntry.Reminder(it.id, it.text, it.at, if (it.at.isBefore(now)) EntryState.PAST else EntryState.UPCOMING)
    }
    return allDay + (timed + reminderEntries).sortedBy { it.sortKey }
}

/**
 * The one timeline row that gets the accent dot: the first timed entry that is running or still
 * to come. All-day events never do. Null when there is none.
 */
fun accentIndex(entries: List<TodayEntry>): Int? = entries.indexOfFirst {
    when (it) {
        is TodayEntry.Event -> !it.event.allDay && it.state != EntryState.PAST
        is TodayEntry.Reminder -> it.state != EntryState.PAST
    }
}.takeIf { it >= 0 }

/** "30 min", "1 h" or "1 h 30 min". */
fun durationText(start: ZonedDateTime, end: ZonedDateTime): String {
    val minutes = Duration.between(start, end).toMinutes().coerceAtLeast(0)
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h == 0L -> "$m min"
        m == 0L -> "$h h"
        else -> "$h h $m min"
    }
}

/** Whether the event runs at any point during [day] in [zone] (all-day events end at the next midnight). */
fun CalEvent.overlapsDay(day: LocalDate, zone: ZoneId): Boolean =
    start.isBefore(day.plusDays(1).atStartOfDay(zone)) && end.isAfter(day.atStartOfDay(zone))

fun daysText(days: Long): String = when (days) {
    0L -> "Today"
    1L -> "Tomorrow"
    else -> "$days days"
}

/** The line under the days count: "to Mum's birthday", or just "Mum's birthday" on the day. */
fun birthdayLabel(b: UpcomingBirthday): String =
    if (b.days == 0L) "${b.name}'s birthday" else "to ${b.name}'s birthday"

data class UpcomingBirthday(val personId: String, val name: String, val date: LocalDate, val days: Long)

fun upcomingBirthdays(people: List<PersonEntity>, today: LocalDate, limit: Int): List<UpcomingBirthday> =
    people.mapNotNull { p ->
        val month = p.birthdayMonth ?: return@mapNotNull null
        val day = p.birthdayDay ?: return@mapNotNull null
        val date = nextBirthday(month, day, today)
        UpcomingBirthday(p.id, p.name, date, ChronoUnit.DAYS.between(today, date))
    }.sortedBy { it.days }.take(limit)
