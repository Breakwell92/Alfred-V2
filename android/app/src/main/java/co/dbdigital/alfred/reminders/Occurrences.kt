package co.dbdigital.alfred.reminders

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime

/** Fixed zone for all reminder maths; never the device zone. */
val ALFRED_ZONE: ZoneId = ZoneId.of("Europe/London")

/**
 * Local time to instant, matching the server's parse_local: a time in the spring-forward gap
 * moves forward by the gap; an ambiguous autumn time takes the earlier (BST) instant.
 * ZonedDateTime.of already resolves both cases that way.
 */
fun toInstant(local: LocalDateTime): Instant = ZonedDateTime.of(local, ALFRED_ZONE).toInstant()

/**
 * First occurrence strictly after [after] (dueLocal itself if still in the future), stepping from [dueLocal]; null for "none".
 * Every repeat takes its time of day from [anchorLocal] (so a 01:30 moved to 02:30 by the
 * spring change goes back to 01:30); monthly and yearly also take its day of month, clamped to
 * the month's length.
 */
fun nextOccurrence(
    anchorLocal: LocalDateTime,
    dueLocal: LocalDateTime,
    repeat: String,
    after: Instant,
): LocalDateTime? {
    if (repeat == "none") return null
    var current = dueLocal
    while (toInstant(current) <= after) {
        current = step(anchorLocal, current, repeat) ?: return null
    }
    return current
}

private fun step(anchor: LocalDateTime, from: LocalDateTime, repeat: String): LocalDateTime? =
    when (repeat) {
        "daily" -> from.toLocalDate().plusDays(1).atTime(anchor.toLocalTime())
        "weekly" -> from.toLocalDate().plusWeeks(1).atTime(anchor.toLocalTime())
        "monthly" -> clampedMonth(anchor, YearMonth.from(from).plusMonths(1))
        "yearly" -> clampedMonth(anchor, YearMonth.from(from).plusYears(1))
        else -> null
    }

private fun clampedMonth(anchor: LocalDateTime, ym: YearMonth): LocalDateTime =
    ym.atDay(minOf(anchor.dayOfMonth, ym.lengthOfMonth())).atTime(anchor.toLocalTime())

/** The birthday date in [year]; 29 February falls on 28 February in non-leap years. */
fun birthdayOn(month: Int, day: Int, year: Int): LocalDate =
    YearMonth.of(year, month).let { it.atDay(minOf(day, it.lengthOfMonth())) }

/** The next birthday on or after [today] (today counts). */
fun nextBirthday(month: Int, day: Int, today: LocalDate): LocalDate {
    val thisYear = birthdayOn(month, day, today.year)
    return if (thisYear >= today) thisYear else birthdayOn(month, day, today.year + 1)
}
