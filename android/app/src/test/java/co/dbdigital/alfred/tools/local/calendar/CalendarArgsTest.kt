package co.dbdigital.alfred.tools.local.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class CalendarArgsTest {
    private val london = ZoneId.of("Europe/London")

    @Test fun parsesWithAndWithoutSeconds() {
        val a = parseLocalDateTime("2026-12-04T13:00", london).getOrThrow()
        val b = parseLocalDateTime("2026-12-04T13:00:00", london).getOrThrow()
        assertEquals(a, b)
        assertEquals(13, a.hour)
        assertEquals(london, a.zone)
    }

    @Test fun rejectsGarbage() {
        listOf("tomorrow", "", "2026-12-04T13:00Z", "2026-12-04T13:00+01:00", "2026-12-04").forEach {
            assertTrue(it, parseLocalDateTime(it, london).isFailure)
        }
    }

    private fun cal(id: Long, type: String, writable: Boolean = true) =
        CalendarInfo(id, "c$id", "a@x", type, writable)

    @Test fun pickDefaultCalendarPrefersSettingThenGoogle() {
        val cals = listOf(cal(1, "local"), cal(2, "com.google"), cal(3, "other"), cal(4, "com.google", false))
        assertEquals(3L, pickDefaultCalendar(cals, 3L)?.id)
        assertEquals(2L, pickDefaultCalendar(cals, 4L)?.id) // setting not writable
        assertEquals(2L, pickDefaultCalendar(cals, null)?.id)
        assertEquals(1L, pickDefaultCalendar(listOf(cal(1, "local"), cal(3, "other")), 99L)?.id)
        assertNull(pickDefaultCalendar(listOf(cal(4, "com.google", false)), null))
    }
}
