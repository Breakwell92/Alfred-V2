package co.dbdigital.alfred.reminders

import co.dbdigital.alfred.lists.PersonEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime

class SchedulePlannerTest {
    private fun at(local: String): Instant = toInstant(LocalDateTime.parse(local))

    private fun reminder(
        id: String = "r1",
        due: String = "2027-06-10T09:00",
        repeat: String = "none",
        snoozedUntil: Instant? = null,
        doneAt: Long? = null,
        deletedAt: Long? = null,
    ) = ReminderEntity(
        id = id, text = "x", anchorLocal = due, dueLocal = due, dueAt = at(due).toEpochMilli(),
        repeat = repeat, personId = null, snoozedUntil = snoozedUntil?.toEpochMilli(), doneAt = doneAt,
        rev = 1, createdAt = 0, updatedAt = 0, deletedAt = deletedAt,
    )

    private fun person(
        id: String = "p1",
        month: Int? = 6,
        day: Int? = 20,
        deletedAt: Long? = null,
    ) = PersonEntity(
        id = id, name = "Sam", nicknames = emptyList(), relationship = null,
        birthdayMonth = month, birthdayDay = day, birthdayYear = null, notes = null,
        rev = 1, createdAt = 0, updatedAt = 0, deletedAt = deletedAt, mergedInto = null,
    )

    private fun plan(
        reminders: List<ReminderEntity> = emptyList(),
        people: List<PersonEntity> = emptyList(),
        notified: Set<String> = emptySet(),
        snoozes: Map<String, Instant> = emptyMap(),
        now: String,
        headsUp: Int = 7,
    ) = SchedulePlanner.plan(reminders, people, notified, snoozes, at(now), headsUp)

    private fun Plan.birthdays(): List<Planned.Birthday> =
        (future + dueNow).filterIsInstance<Planned.Birthday>()

    @Test
    fun oneOff_future_isPlannedAtDueAt() {
        val p = plan(reminders = listOf(reminder()), now = "2027-06-09T12:00")
        assertEquals(
            listOf(Planned.Reminder("r:r1:${at("2027-06-10T09:00").toEpochMilli()}", at("2027-06-10T09:00"), "r1")),
            p.future,
        )
        assertTrue(p.dueNow.isEmpty())
    }

    @Test
    fun snoozed_firesAtEarlierOfSnoozeAndDue() {
        // Repeating: the earlier of snooze and due.
        val daily = reminder(repeat = "daily", snoozedUntil = at("2027-06-09T15:00"))
        val p1 = plan(reminders = listOf(daily), now = "2027-06-09T12:00")
        assertEquals(at("2027-06-09T15:00"), p1.future.single().at)
        val dailyLaterSnooze = reminder(repeat = "daily", snoozedUntil = at("2027-06-11T15:00"))
        val p2 = plan(reminders = listOf(dailyLaterSnooze), now = "2027-06-09T12:00")
        assertEquals(at("2027-06-10T09:00"), p2.future.single().at)
        // One-off that already fired: the snooze wins even though due is past.
        val fired = reminder(due = "2027-06-09T09:00", snoozedUntil = at("2027-06-09T15:00"))
        val p3 = plan(reminders = listOf(fired), now = "2027-06-09T12:00")
        assertEquals(at("2027-06-09T15:00"), p3.future.single().at)
        assertTrue(p3.dueNow.isEmpty())
    }

    @Test
    fun done_and_tombstoned_notPlanned() {
        val p = plan(
            reminders = listOf(
                reminder(id = "done", doneAt = 1),
                reminder(id = "gone", deletedAt = 1),
                reminder(id = "pastDone", due = "2027-06-01T09:00", doneAt = 1),
                reminder(id = "pastGone", due = "2027-06-01T09:00", deletedAt = 1),
            ),
            now = "2027-06-09T12:00",
        )
        assertTrue(p.future.isEmpty())
        assertTrue(p.dueNow.isEmpty())
    }

    @Test
    fun overdue_notNotified_isDueNow_once() {
        val r = reminder(due = "2027-06-09T09:00")
        val key = "r:r1:${at("2027-06-09T09:00").toEpochMilli()}"
        val p = plan(reminders = listOf(r), now = "2027-06-09T12:00")
        assertEquals(listOf(key), p.dueNow.map { it.key })
        assertTrue(p.future.isEmpty())
        val again = plan(reminders = listOf(r), notified = setOf(key), now = "2027-06-09T12:00")
        assertTrue(again.dueNow.isEmpty())
        assertTrue(again.future.isEmpty())
    }

    @Test
    fun threeDaysOff_daily_givesSingleDueNow() {
        val r = reminder(due = "2027-06-06T09:00", repeat = "daily")
        val p = plan(reminders = listOf(r), now = "2027-06-09T12:00")
        assertEquals(1, p.dueNow.size)
        assertEquals("r1", (p.dueNow.single() as Planned.Reminder).reminderId)
        assertTrue(p.future.isEmpty())
    }

    @Test
    fun birthday_headsUp_and_day_at_9am_london() {
        val p = plan(people = listOf(person()), now = "2027-06-01T12:00")
        val date = LocalDate.of(2027, 6, 20)
        assertEquals(
            listOf(
                Planned.Birthday("b:p1:2027-06-20:headsup", at("2027-06-13T09:00"), "p1", date, BirthdayKind.HeadsUp),
                Planned.Birthday("b:p1:2027-06-20:day", at("2027-06-20T09:00"), "p1", date, BirthdayKind.Day),
            ),
            p.future.sortedBy { it.at },
        )
        assertTrue(p.dueNow.isEmpty())
    }

    @Test
    fun headsUp_zero_disables() {
        val p = plan(people = listOf(person()), now = "2027-06-01T12:00", headsUp = 0)
        assertEquals(listOf("b:p1:2027-06-20:day"), p.future.map { it.key })
    }

    @Test
    fun headsUp_passed_but_birthday_not_skipsHeadsUp() {
        val p = plan(people = listOf(person()), now = "2027-06-15T12:00")
        assertEquals(listOf("b:p1:2027-06-20:day"), p.future.map { it.key })
        assertTrue(p.dueNow.isEmpty())
    }

    @Test
    fun headsUp_today_after9am_isDueNow() {
        val p = plan(people = listOf(person()), now = "2027-06-13T10:00")
        assertEquals(listOf("b:p1:2027-06-20:headsup"), p.dueNow.map { it.key })
        assertEquals(listOf("b:p1:2027-06-20:day"), p.future.map { it.key })
    }

    @Test
    fun birthday_today_after9am_isDueNow_unless_notified() {
        val p = plan(people = listOf(person()), now = "2027-06-20T10:00")
        assertEquals(listOf("b:p1:2027-06-20:day"), p.dueNow.map { it.key })
        val done = plan(people = listOf(person()), notified = setOf("b:p1:2027-06-20:day"), now = "2027-06-20T10:00")
        assertTrue(done.dueNow.isEmpty())
        assertTrue(done.future.isEmpty())
    }

    @Test
    fun birthday_missed_yesterday_notShown() {
        val p = plan(people = listOf(person()), now = "2027-06-21T08:00")
        assertTrue(p.dueNow.isEmpty())
        // Next year's heads-up is the next thing planned, not yesterday's birthday.
        assertTrue(p.birthdays().all { it.date == LocalDate.of(2028, 6, 20) })
        assertEquals(listOf("b:p1:2028-06-20:headsup", "b:p1:2028-06-20:day"), p.future.sortedBy { it.at }.map { it.key })
    }

    @Test
    fun feb29_person_in_2027_on_feb28() {
        val p = plan(people = listOf(person(month = 2, day = 29)), now = "2027-02-01T12:00")
        val day = p.future.single { it.key.endsWith(":day") }
        assertEquals("b:p1:2027-02-28:day", day.key)
        assertEquals(at("2027-02-28T09:00"), day.at)
    }

    @Test
    fun birthdaySnooze_replacesTime() {
        val key = "b:p1:2027-06-20:day"
        val p = plan(
            people = listOf(person()),
            snoozes = mapOf(key to at("2027-06-20T10:00")),
            now = "2027-06-20T09:30",
            headsUp = 0,
        )
        assertEquals(at("2027-06-20T10:00"), p.future.single().at)
        assertEquals(key, p.future.single().key)
        // Once the snoozed time has come it is due now, though the key was already notified.
        val due = plan(
            people = listOf(person()),
            notified = setOf(key),
            snoozes = mapOf(key to at("2027-06-20T10:00")),
            now = "2027-06-20T10:05",
            headsUp = 0,
        )
        assertEquals(listOf(key), due.dueNow.map { it.key })
    }

    @Test
    fun deletedPerson_noBirthday() {
        val p = plan(
            people = listOf(person(deletedAt = 1), person(id = "p2", month = null, day = null)),
            now = "2027-06-01T12:00",
        )
        assertTrue(p.future.isEmpty())
        assertTrue(p.dueNow.isEmpty())
    }
}
