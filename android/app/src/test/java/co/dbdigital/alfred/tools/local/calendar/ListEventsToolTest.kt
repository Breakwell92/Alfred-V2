package co.dbdigital.alfred.tools.local.calendar

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class ListEventsToolTest {
    private val london = ZoneId.of("Europe/London")
    private val clock = Clock.fixed(Instant.parse("2026-12-02T09:00:00Z"), london)

    private class Fake(val events: List<EventInstance> = emptyList(), val fail: Exception? = null) : CalendarGateway {
        override suspend fun calendars(): List<CalendarInfo> = emptyList()
        override suspend fun instances(from: Instant, to: Instant): List<EventInstance> {
            fail?.let { throw it }
            return events
        }
        override suspend fun insert(e: NewEvent): Long = 0
    }

    private fun z(s: String) = ZonedDateTime.parse(s)
    private fun args() = buildJsonObject { put("start", "2026-12-04T00:00"); put("end", "2026-12-05T00:00") }

    @Test fun listEventsFormatsCompactly() = runBlocking {
        val g = Fake(listOf(
            EventInstance(1, "Holiday", z("2026-12-04T00:00:00Z[Europe/London]"), z("2026-12-05T00:00:00Z[Europe/London]"), null, null, true),
            EventInstance(2, "Lunch with Sam", z("2026-12-04T13:00:00Z[Europe/London]"), z("2026-12-04T14:00:00Z[Europe/London]"), "Côte", null, false),
            EventInstance(3, "Standup", z("2026-12-04T15:00:00Z[Europe/London]"), z("2026-12-04T15:15:00Z[Europe/London]"), "  ", null, false),
        ))
        val r = ListEventsTool(g, clock).call(args())
        assertEquals(
            listOf("Fri 4 Dec (all day) Holiday\nFri 4 Dec 13:00–14:00 Lunch with Sam @ Côte\nFri 4 Dec 15:00–15:15 Standup"),
            r.content,
        )
    }

    @Test fun noEvents() = runBlocking {
        assertEquals(listOf("No events."), ListEventsTool(Fake(), clock).call(args()).content)
    }

    @Test fun listEventsPermissionErrorIsErrorResult() = runBlocking {
        val r = ListEventsTool(Fake(fail = SecurityException()), clock).call(args())
        assertTrue(r.isError)
        assertEquals(listOf("I don't have calendar permission. Open the Alfred app to allow it."), r.content)
    }

    @Test fun badArgsAreError() = runBlocking {
        val r = ListEventsTool(Fake(), clock).call(buildJsonObject { put("start", "nope"); put("end", "2026-12-05T00:00") })
        assertTrue(r.isError)
    }
}
