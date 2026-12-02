package co.dbdigital.alfred.reminders

import co.dbdigital.alfred.lists.PersonEntity
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

enum class BirthdayKind(val keyName: String) { HeadsUp("headsup"), Day("day") }

/** Notified keys: `r:<reminderId>:<fireAtEpochMillis>` and `b:<personId>:<yyyy-mm-dd>:<headsup|day>`. */
fun reminderKey(reminderId: String, fireAt: Long): String = "r:$reminderId:$fireAt"

fun birthdayKey(personId: String, date: LocalDate, kind: BirthdayKind): String = "b:$personId:$date:${kind.keyName}"

/** A key taken apart again; null for anything that isn't one of ours. */
sealed interface ParsedKey {
    data class Reminder(val reminderId: String) : ParsedKey
    data class Birthday(val personId: String, val date: LocalDate, val kind: BirthdayKind) : ParsedKey
}

fun parseKey(key: String): ParsedKey? {
    val parts = key.split(':')
    return try {
        when {
            parts.size == 3 && parts[0] == "r" && parts[2].toLongOrNull() != null -> ParsedKey.Reminder(parts[1])
            parts.size == 4 && parts[0] == "b" -> {
                val kind = BirthdayKind.values().firstOrNull { it.keyName == parts[3] } ?: return null
                ParsedKey.Birthday(parts[1], LocalDate.parse(parts[2]), kind)
            }
            else -> null
        }
    } catch (e: java.time.format.DateTimeParseException) {
        null
    }
}

/** One notification to show: an alarm to set (future) or one to show straight away (due now). */
sealed interface Planned {
    val key: String
    val at: Instant

    data class Reminder(override val key: String, override val at: Instant, val reminderId: String) : Planned

    /** [date] is the birthday the notification is for, also for a heads-up. */
    data class Birthday(
        override val key: String,
        override val at: Instant,
        val personId: String,
        val date: LocalDate,
        val kind: BirthdayKind,
    ) : Planned
}

data class Plan(val future: List<Planned>, val dueNow: List<Planned>)

/**
 * Decides which notifications to schedule and which are already due. Pure: no clock, no
 * Android types. Everything is anchored to 09:00 London for birthdays.
 */
object SchedulePlanner {
    private val NINE_AM = LocalTime.of(9, 0)

    /**
     * [future] gets an alarm each; [dueNow] is shown straight away. A reminder is due now when its
     * fire time has passed and its key isn't in [notified]; a repeating reminder missed for days
     * still gives one. A birthday notification is due now only when its own date is today in
     * London (yesterday's is dropped, not shown late). A [birthdaySnoozes] entry replaces that
     * key's time, and is shown once reached even though the key was notified before the snooze.
     * [headsUpDays] 0 turns heads-ups off; a heads-up whose date has passed is skipped.
     */
    fun plan(
        reminders: List<ReminderEntity>,
        people: List<PersonEntity>,
        notified: Set<String>,
        birthdaySnoozes: Map<String, Instant>,
        now: Instant,
        headsUpDays: Int,
    ): Plan {
        val future = mutableListOf<Planned>()
        val dueNow = mutableListOf<Planned>()
        val today = now.atZone(ALFRED_ZONE).toLocalDate()

        for (r in reminders) {
            if (r.deletedAt != null || r.doneAt != null) continue
            val at = Instant.ofEpochMilli(r.fireAt)
            val key = reminderKey(r.id, r.fireAt)
            if (at > now) future += Planned.Reminder(key, at, r.id)
            else if (key !in notified) dueNow += Planned.Reminder(key, at, r.id)
        }

        for (p in people) {
            val month = p.birthdayMonth
            val day = p.birthdayDay
            if (p.deletedAt != null || month == null || day == null) continue
            val date = nextBirthday(month, day, today)
            if (headsUpDays > 0) {
                val headsUpDate = date.minusDays(headsUpDays.toLong())
                if (headsUpDate >= today) {
                    birthday(p.id, date, headsUpDate, BirthdayKind.HeadsUp, notified, birthdaySnoozes, now, today, future, dueNow)
                }
            }
            birthday(p.id, date, date, BirthdayKind.Day, notified, birthdaySnoozes, now, today, future, dueNow)
        }
        return Plan(future.sortedBy { it.at }, dueNow.sortedBy { it.at })
    }

    private fun birthday(
        personId: String,
        date: LocalDate,
        fireDate: LocalDate,
        kind: BirthdayKind,
        notified: Set<String>,
        snoozes: Map<String, Instant>,
        now: Instant,
        today: LocalDate,
        future: MutableList<Planned>,
        dueNow: MutableList<Planned>,
    ) {
        val key = birthdayKey(personId, date, kind)
        val snoozedTo = snoozes[key]
        if (snoozedTo == null && key in notified) return
        val at = snoozedTo ?: toInstant(fireDate.atTime(NINE_AM))
        val planned = Planned.Birthday(key, at, personId, date, kind)
        when {
            at > now -> future += planned
            snoozedTo != null || fireDate == today -> dueNow += planned
        }
    }
}
