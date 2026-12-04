package co.dbdigital.alfred.ui.home

import co.dbdigital.alfred.lists.PersonEntity
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeLogicTest {
    private val london = ZoneId.of("Europe/London")
    private fun at(h: Int, m: Int, day: Int = 4) = ZonedDateTime.of(2026, 12, day, h, m, 0, 0, london)
    private val now = at(15, 22)

    private fun event(
        id: Long, start: ZonedDateTime, end: ZonedDateTime, allDay: Boolean = false,
        location: String? = null, description: String? = null,
    ) = CalEvent(id, "Event $id", start, end, location, description, allDay)

    private fun person(id: String, month: Int?, day: Int?) = PersonEntity(
        id = id, name = "P$id", nicknames = emptyList(), relationship = null,
        birthdayMonth = month, birthdayDay = day, birthdayYear = null, notes = null,
        rev = 0, createdAt = 0, updatedAt = 0, deletedAt = null, mergedInto = null,
    )

    @Test fun greetingByTimeOfDay() {
        assertEquals("Good morning, Dan", greeting(LocalTime.of(5, 0), "Dan"))
        assertEquals("Good morning", greeting(LocalTime.of(11, 59), null))
        assertEquals("Good afternoon, Dan", greeting(LocalTime.of(12, 0), "Dan"))
        assertEquals("Good evening", greeting(LocalTime.of(18, 0), "  "))
        assertEquals("Good evening, Dan", greeting(LocalTime.of(4, 59), "Dan"))
    }

    @Test fun dateHeaderFormat() {
        assertEquals("Friday 4 December", dateHeader(LocalDate.of(2026, 12, 4)))
    }

    @Test fun countdown() {
        assertEquals("Now", countdownText(ZonedDateTime.of(2026, 12, 4, 15, 22, 30, 0, london), now))
        assertEquals("Now", countdownText(at(15, 0), now))
        assertEquals("in 38 min", countdownText(at(16, 0), now))
        assertEquals("in 1 h", countdownText(at(16, 22), now))
        assertEquals("in 2 h 5 min", countdownText(at(17, 27), now))
        assertEquals("Tomorrow 09:10", countdownText(at(9, 10, day = 5), now))
    }

    @Test fun nextUpSkipsAllDay() {
        val allDay = event(1, at(0, 0), at(0, 0, 5), allDay = true)
        val timed = event(2, at(17, 0), at(18, 0))
        assertEquals(2L, nextUp(listOf(allDay, timed), now)?.id)
    }

    @Test fun nextUpPrefersRunningEvent() {
        val running = event(1, at(15, 0), at(16, 0))
        val later = event(2, at(17, 0), at(18, 0))
        assertEquals(1L, nextUp(listOf(later, running), now)?.id)
    }

    @Test fun nextUpNullWhenAllEnded() {
        assertNull(nextUp(listOf(event(1, at(9, 0), at(10, 0))), now))
    }

    @Test fun nextUpNullAfterEndOfTomorrow() {
        assertNull(nextUp(listOf(event(1, at(9, 0, day = 6), at(10, 0, day = 6))), now))
        assertEquals(1L, nextUp(listOf(event(1, at(23, 30, day = 5), at(23, 59, day = 5))), now)?.id)
    }

    @Test fun videoLinks() {
        assertEquals(
            "https://meet.google.com/abc-defg-hij",
            findVideoLink("https://meet.google.com/abc-defg-hij", null),
        )
        assertEquals(
            "https://us02web.zoom.us/j/123",
            findVideoLink(null, "Join here: https://us02web.zoom.us/j/123 at the time."),
        )
        val teams = "https://teams.microsoft.com/l/meetup-join/19%3ameeting_abc/0?context=x"
        assertEquals(teams, findVideoLink("Online", "Link $teams"))
        assertNull(findVideoLink("Room 4", "Bring notes"))
        assertNull(findVideoLink("https://example.com/zoom.us", null))
    }

    @Test fun remindAtFiveMinutesBefore() {
        assertEquals(at(15, 55), remindAt(at(16, 0), now))
        assertNull(remindAt(at(15, 26), now))
    }

    @Test fun reminderWhenArgIsLondonLocal() {
        assertEquals("2026-12-04T15:55", reminderWhenArg(at(15, 55)))
        val utc = ZonedDateTime.of(2026, 7, 10, 15, 55, 0, 0, ZoneId.of("UTC"))
        assertEquals("2026-07-10T16:55", reminderWhenArg(utc))
    }

    @Test fun timeline() {
        val allDay = event(1, at(0, 0), at(0, 0, 5), allDay = true)
        val current = event(2, at(15, 0), at(16, 0))
        val upcoming = event(3, at(18, 0), at(19, 0))
        val reminders = listOf(
            ReminderInput("r1", "Early", at(6, 45)),
            ReminderInput("r2", "Later", at(17, 0)),
        )
        val result = todayTimeline(listOf(upcoming, current, allDay), reminders, now)
        assertEquals(listOf(1L, -1L, 2L, -2L, 3L), result.map {
            when (it) {
                is TodayEntry.Event -> it.event.id
                is TodayEntry.Reminder -> if (it.id == "r1") -1L else -2L
            }
        })
        val states = result.map {
            when (it) {
                is TodayEntry.Event -> it.state
                is TodayEntry.Reminder -> it.state
            }
        }
        assertEquals(
            listOf(EntryState.CURRENT, EntryState.PAST, EntryState.CURRENT, EntryState.UPCOMING, EntryState.UPCOMING),
            states,
        )
    }

    @Test fun timelineAllDayFirstThenByTime() {
        val allDay = event(1, at(0, 0), at(0, 0, 5), allDay = true)
        val timed = event(2, at(8, 0), at(9, 0))
        val r = ReminderInput("r", "x", at(7, 0))
        val ids = todayTimeline(listOf(timed, allDay), listOf(r), now).map { it.sortKey }
        assertEquals(listOf(at(0, 0), at(7, 0), at(8, 0)), ids)
    }

    @Test fun timelineRemindersOnly() {
        val result = todayTimeline(emptyList(), listOf(ReminderInput("r", "x", at(16, 0))), now)
        assertEquals(1, result.size)
        assertEquals(EntryState.UPCOMING, (result[0] as TodayEntry.Reminder).state)
    }

    @Test fun reminderAtNowIsUpcoming() {
        val result = todayTimeline(emptyList(), listOf(ReminderInput("r", "x", now)), now)
        assertEquals(EntryState.UPCOMING, (result[0] as TodayEntry.Reminder).state)
    }

    @Test fun daysTextForms() {
        assertEquals("Today", daysText(0))
        assertEquals("Tomorrow", daysText(1))
        assertEquals("9 days", daysText(9))
    }

    @Test fun birthdayLabelDropsToOnTheDay() {
        val d = java.time.LocalDate.of(2026, 12, 4)
        assertEquals("Mum's birthday", birthdayLabel(UpcomingBirthday("p", "Mum", d, 0)))
        assertEquals("to Mum's birthday", birthdayLabel(UpcomingBirthday("p", "Mum", d, 1)))
    }

    @Test fun upcomingBirthdaysSortedCappedAndSkipsMissing() {
        val today = LocalDate.of(2026, 12, 4)
        val people = listOf(
            person("far", 12, 3),
            person("none", null, null),
            person("today", 12, 4),
            person("soon", 12, 10),
            person("next", 12, 6),
        )
        val result = upcomingBirthdays(people, today, 3)
        assertEquals(listOf("today", "next", "soon"), result.map { it.personId })
        assertEquals(0L, result[0].days)
        assertEquals(2L, result[1].days)
        assertEquals(LocalDate.of(2026, 12, 10), result[2].date)
        assertTrue(upcomingBirthdays(people, today, 10).size == 4)
    }

    @Test fun durationTextInMinutesAndHours() {
        assertEquals("30 min", durationText(at(16, 0), at(16, 30)))
        assertEquals("1 h", durationText(at(16, 0), at(17, 0)))
        assertEquals("1 h 30 min", durationText(at(16, 0), at(17, 30)))
        assertEquals("0 min", durationText(at(16, 0), at(16, 0)))
    }

    @Test fun overlapsDayKeepsOnlyEventsTouchingThatDay() {
        val today = now.toLocalDate()
        assertTrue(event(1, at(9, 0), at(10, 0)).overlapsDay(today, london))
        assertTrue(event(2, at(23, 0, day = 3), at(1, 0)).overlapsDay(today, london))
        assertTrue(event(3, at(0, 0), at(0, 0, day = 5), allDay = true).overlapsDay(today, london))
        assertTrue(!event(4, at(9, 0, day = 5), at(10, 0, day = 5)).overlapsDay(today, london))
        assertTrue(!event(5, at(0, 0, day = 3), at(0, 0), allDay = true).overlapsDay(today, london))
    }

    @Test fun accentIndexSkipsAllDayAndPicksUpcoming() {
        val entries = listOf(
            TodayEntry.Event(event(1, at(0, 0), at(0, 0, day = 5), allDay = true), EntryState.CURRENT),
            TodayEntry.Event(event(2, at(9, 0), at(10, 0)), EntryState.PAST),
            TodayEntry.Reminder("r", "Call", at(16, 0), EntryState.UPCOMING),
            TodayEntry.Event(event(3, at(17, 0), at(18, 0)), EntryState.UPCOMING),
        )
        assertEquals(2, accentIndex(entries))
    }

    @Test fun accentIndexPrefersRunningEvent() {
        val entries = listOf(
            TodayEntry.Event(event(1, at(15, 0), at(16, 0)), EntryState.CURRENT),
            TodayEntry.Event(event(2, at(17, 0), at(18, 0)), EntryState.UPCOMING),
        )
        assertEquals(0, accentIndex(entries))
    }

    @Test fun accentIndexNullWithOnlyPastAndAllDay() {
        val entries = listOf(
            TodayEntry.Event(event(1, at(0, 0), at(0, 0, day = 5), allDay = true), EntryState.CURRENT),
            TodayEntry.Reminder("r", "Gym", at(6, 45), EntryState.PAST),
        )
        assertNull(accentIndex(entries))
        assertNull(accentIndex(emptyList()))
    }
}
