package co.dbdigital.alfred.reminders

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

class OccurrencesTest {
    private fun ldt(s: String) = LocalDateTime.parse(s)

    private fun next(anchor: String, due: String, repeat: String, now: String = due): LocalDateTime? =
        nextOccurrence(ldt(anchor), ldt(due), repeat, toInstant(ldt(now)))

    @Test
    fun daily_keeps_9am_across_spring_and_autumn_change() {
        assertEquals(ldt("2027-03-28T09:00"), next("2027-03-20T09:00", "2027-03-27T09:00", "daily"))
        assertEquals(ldt("2027-10-31T09:00"), next("2027-10-20T09:00", "2027-10-30T09:00", "daily"))
        assertEquals(ldt("2027-11-01T09:00"), next("2027-10-20T09:00", "2027-10-31T09:00", "daily"))
    }

    @Test
    fun daily_and_weekly_at_0130_keep_0130_after_spring_change() {
        // The server stores 01:30 on 28 March 2027 (in the gap); an older one stored 02:30.
        assertEquals(ldt("2027-03-29T01:30"), next("2027-03-20T01:30", "2027-03-28T02:30", "daily"))
        assertEquals(ldt("2027-03-29T01:30"), next("2027-03-20T01:30", "2027-03-28T01:30", "daily"))
        assertEquals(ldt("2027-04-04T01:30"), next("2027-03-21T01:30", "2027-03-28T02:30", "weekly"))
    }

    @Test
    fun weekly_adds_seven_days() {
        assertEquals(ldt("2027-06-10T18:30"), next("2027-06-03T18:30", "2027-06-03T18:30", "weekly"))
    }

    @Test
    fun monthly_31st_goes_30apr_then_31may() {
        val anchor = "2027-01-31T09:00"
        val apr = next(anchor, "2027-03-31T09:00", "monthly")
        assertEquals(ldt("2027-04-30T09:00"), apr)
        assertEquals(ldt("2027-05-31T09:00"), next(anchor, apr.toString(), "monthly"))
    }

    @Test
    fun monthly_31st_feb_non_leap_is_28th() {
        assertEquals(ldt("2027-02-28T09:00"), next("2027-01-31T09:00", "2027-01-31T09:00", "monthly"))
        assertEquals(ldt("2028-02-29T09:00"), next("2027-01-31T09:00", "2028-01-31T09:00", "monthly"))
    }

    @Test
    fun yearly_feb29_anchor_is_feb28_in_2027() {
        val anchor = "2024-02-29T09:00"
        assertEquals(ldt("2027-02-28T09:00"), next(anchor, "2026-02-28T09:00", "yearly"))
        assertEquals(ldt("2028-02-29T09:00"), next(anchor, "2027-02-28T09:00", "yearly"))
    }

    @Test
    fun skips_missed_occurrences() {
        val now = toInstant(ldt("2027-06-10T10:00"))
        val result = nextOccurrence(ldt("2027-06-07T09:00"), ldt("2027-06-07T09:00"), "daily", now)
        assertEquals(ldt("2027-06-11T09:00"), result)
    }

    @Test
    fun future_due_is_returned_unchanged() {
        val after = toInstant(ldt("2027-06-10T15:00"))
        val result = nextOccurrence(ldt("2027-06-01T09:00"), ldt("2027-06-11T09:00"), "daily", after)
        assertEquals(ldt("2027-06-11T09:00"), result)
    }

    @Test
    fun none_returns_null() {
        assertNull(next("2027-06-07T09:00", "2027-06-07T09:00", "none"))
    }

    @Test
    fun gap_time_moves_forward() {
        // 01:30 on 2027-03-28 does not exist in London; the server moves it forward to 02:30 BST (01:30Z).
        assertEquals(Instant.parse("2027-03-28T01:30:00Z"), toInstant(ldt("2027-03-28T01:30")))
    }

    @Test
    fun overlap_takes_earlier() {
        // 01:30 on 2027-10-31 occurs twice; the earlier is BST (00:30Z).
        assertEquals(Instant.parse("2027-10-31T00:30:00Z"), toInstant(ldt("2027-10-31T01:30")))
    }

    @Test
    fun nextBirthday_today_counts() {
        val today = LocalDate.of(2027, 6, 10)
        assertEquals(today, nextBirthday(6, 10, today))
        assertEquals(LocalDate.of(2028, 6, 9), nextBirthday(6, 9, today))
        assertEquals(LocalDate.of(2027, 12, 25), nextBirthday(12, 25, today))
    }

    @Test
    fun nextBirthday_feb29() {
        assertEquals(LocalDate.of(2027, 2, 28), birthdayOn(2, 29, 2027))
        assertEquals(LocalDate.of(2028, 2, 29), birthdayOn(2, 29, 2028))
        assertEquals(LocalDate.of(2027, 2, 28), nextBirthday(2, 29, LocalDate.of(2026, 12, 2)))
        assertEquals(LocalDate.of(2028, 2, 29), nextBirthday(2, 29, LocalDate.of(2027, 3, 1)))
    }
}
