package co.dbdigital.alfred.reminders

import co.dbdigital.alfred.lists.GiftIdeaEntity
import co.dbdigital.alfred.lists.PersonEntity
import co.dbdigital.alfred.people.PeopleRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime

/** Shows and withdraws notifications; [ReminderNotifier] in the app, a fake in tests. */
interface Notifier {
    fun showReminder(r: ReminderEntity, person: PersonEntity?)
    fun showBirthday(p: PersonEntity, date: LocalDate, kind: BirthdayKind, gifts: List<GiftIdeaEntity>)
    fun cancel(key: String)
}

/**
 * Decides what an alarm, a Done tap or a Snooze tap does. Everything is re-read from the cache,
 * so an alarm that outlived its reminder (or its birthday) shows nothing. No Android types.
 */
class FireHandler(
    private val repo: ReminderRepository,
    private val people: PeopleRepository,
    private val notifier: Notifier,
    private val clock: () -> Instant,
    private val headsUpDays: suspend () -> Int,
) {
    /** One at a time: an alarm and a reschedule can fire the same key together, and it must show once. */
    private val lock = Mutex()

    suspend fun onFire(key: String) = lock.withLock {
        val now = clock()
        pruneOldBirthdaySnoozes(now)
        when (val parsed = parseKey(key)) {
            is ParsedKey.Reminder -> fireReminder(key, parsed.reminderId, now)
            is ParsedKey.Birthday -> fireBirthday(key, parsed, now)
            null -> Unit
        }
    }

    suspend fun onDone(key: String) = lock.withLock {
        val parsed = parseKey(key)
        if (parsed is ParsedKey.Reminder) {
            val r = repo.get(parsed.reminderId)
            if (r != null && r.repeat == "none") repo.markDone(r.id, clock())
        }
        notifier.cancel(key)
    }

    suspend fun onSnooze(key: String) = lock.withLock {
        val until = clock().plusSeconds(SNOOZE_SECONDS)
        when (val parsed = parseKey(key)) {
            is ParsedKey.Reminder -> repo.snooze(parsed.reminderId, until)
            is ParsedKey.Birthday -> repo.snoozeBirthday(key, until)
            null -> Unit
        }
        notifier.cancel(key)
    }

    private suspend fun fireReminder(key: String, id: String, now: Instant) {
        val r = repo.get(id) ?: return
        if (r.deletedAt != null || r.doneAt != null) return
        if (reminderKey(r.id, r.fireAt) != key || repo.wasNotified(key)) return

        val person = r.personId?.let { people.person(it).first() }
        notifier.showReminder(r, person)
        repo.markNotified(key, now)

        val snoozeFired = r.snoozedUntil != null && (r.repeat == "none" || r.snoozedUntil < r.dueAt)
        if (snoozeFired) {
            repo.clearSnooze(r.id)
        } else {
            val next = nextOccurrence(LocalDateTime.parse(r.anchorLocal), LocalDateTime.parse(r.dueLocal), r.repeat, now)
            if (next != null) repo.advance(r.id, next, toInstant(next))
        }
    }

    private suspend fun fireBirthday(key: String, parsed: ParsedKey.Birthday, now: Instant) {
        val snoozed = key in repo.birthdaySnoozes()
        if (repo.wasNotified(key) && !snoozed) return
        if (parsed.kind == BirthdayKind.HeadsUp && headsUpDays() <= 0) return
        val person = people.person(parsed.personId).first()?.takeIf { it.deletedAt == null } ?: return
        val month = person.birthdayMonth ?: return
        val day = person.birthdayDay ?: return
        if (birthdayOn(month, day, parsed.date.year) != parsed.date) return

        val gifts = if (parsed.kind == BirthdayKind.HeadsUp) {
            people.giftIdeas(person.id).first().filter { !it.bought && it.deletedAt == null }.take(MAX_GIFTS)
        } else {
            emptyList()
        }
        notifier.showBirthday(person, parsed.date, parsed.kind, gifts)
        repo.markNotified(key, now)
        repo.clearBirthdaySnooze(key)
    }

    /** A snooze for a birthday that is already over can never fire; drop it. */
    private suspend fun pruneOldBirthdaySnoozes(now: Instant) {
        val today = now.atZone(ALFRED_ZONE).toLocalDate()
        for (key in repo.birthdaySnoozes().keys) {
            val parsed = parseKey(key) as? ParsedKey.Birthday ?: continue
            if (parsed.date < today) repo.clearBirthdaySnooze(key)
        }
    }

    private companion object {
        const val SNOOZE_SECONDS = 60L * 60
        const val MAX_GIFTS = 3
    }
}
