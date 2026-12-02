package co.dbdigital.alfred.tools.local.calendar

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class CreateEventToolTest {
    private val london = ZoneId.of("Europe/London")
    private val clock = Clock.fixed(Instant.parse("2026-12-02T09:00:00Z"), london)

    private class Fake(
        val cals: List<CalendarInfo> = listOf(CalendarInfo(7, "Dan", "dan@gmail.com", "com.google", true)),
        val fail: Exception? = null,
    ) : CalendarGateway {
        val inserted = mutableListOf<NewEvent>()
        override suspend fun calendars(): List<CalendarInfo> { fail?.let { throw it }; return cals }
        override suspend fun instances(from: Instant, to: Instant): List<EventInstance> = emptyList()
        override suspend fun insert(e: NewEvent): Long { inserted += e; return 42 }
    }

    private fun tool(g: Fake, setting: Long? = null) = CreateEventTool(g, clock) { setting }
    private fun args(b: JsonObjectBuilder.() -> Unit) = buildJsonObject(b)

    @Test fun defaultDurationIsSixtyMinutes() = runBlocking {
        val g = Fake()
        val r = tool(g).call(args { put("title", "Lunch with Sam"); put("start", "2026-12-04T13:00"); put("location", "Côte") })
        assertFalse(r.isError)
        assertEquals(listOf("Added Lunch with Sam, Fri 4 Dec 13:00–14:00"), r.content)
        assertEquals(14, g.inserted.single().end.hour)
        assertEquals(7L, g.inserted.single().calendarId)
        assertEquals("Côte", g.inserted.single().location)
    }

    @Test fun clockChangeHandled() = runBlocking {
        val g = Fake()
        tool(g).call(args { put("title", "Early"); put("start", "2026-03-29T00:30"); put("durationMinutes", 120) })
        val e = g.inserted.single()
        assertEquals(ZonedDateTime.parse("2026-03-29T03:30+01:00[Europe/London]"), e.end)
        assertEquals(120L, Duration.between(e.start, e.end).toMinutes())
    }

    @Test fun endWinsOverDuration() = runBlocking {
        val g = Fake()
        tool(g).call(args { put("title", "X"); put("start", "2026-12-04T13:00"); put("end", "2026-12-04T15:00"); put("durationMinutes", 30) })
        assertEquals(15, g.inserted.single().end.hour)
    }

    @Test fun rejectsEndBeforeStart() = runBlocking {
        val g = Fake()
        val r = tool(g).call(args { put("title", "X"); put("start", "2026-12-04T13:00"); put("end", "2026-12-04T13:00") })
        assertTrue(r.isError)
        assertEquals(listOf("The end time must be after the start."), r.content)
        assertTrue(g.inserted.isEmpty())
    }

    @Test fun badDurationAndMissingTitleAreErrors() = runBlocking {
        assertTrue(tool(Fake()).call(args { put("title", "X"); put("start", "2026-12-04T13:00"); put("durationMinutes", 0) }).isError)
        assertTrue(tool(Fake()).call(args { put("title", "X"); put("start", "2026-12-04T13:00"); put("durationMinutes", 1441) }).isError)
        assertTrue(tool(Fake()).call(args { put("title", " "); put("start", "2026-12-04T13:00") }).isError)
    }

    @Test fun noWritableCalendarIsError() = runBlocking {
        val g = Fake(cals = listOf(CalendarInfo(1, "Ro", "a", "com.google", false)))
        val r = tool(g).call(args { put("title", "X"); put("start", "2026-12-04T13:00") })
        assertTrue(r.isError)
        assertEquals(listOf("I can't find a calendar I can add to."), r.content)
    }

    @Test fun permissionErrorIsErrorResult() = runBlocking {
        val r = tool(Fake(fail = SecurityException())).call(args { put("title", "X"); put("start", "2026-12-04T13:00") })
        assertTrue(r.isError)
        assertEquals(listOf("I don't have calendar permission. Open the Alfred app to allow it."), r.content)
    }
}
