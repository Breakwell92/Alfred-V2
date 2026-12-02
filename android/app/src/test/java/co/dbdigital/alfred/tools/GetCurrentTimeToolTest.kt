package co.dbdigital.alfred.tools

import co.dbdigital.alfred.tools.local.time.GetCurrentTimeTool
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class GetCurrentTimeToolTest {
    @Test
    fun returnsZoneAndTime() = runTest {
        val clock = Clock.fixed(Instant.parse("2026-12-02T15:30:00Z"), ZoneId.of("Europe/London"))
        val tool = GetCurrentTimeTool(clock)
        assertEquals("get_current_time", tool.definition.name)
        val result = tool.call(buildJsonObject { })
        assertFalse(result.isError)
        val text = result.content.joinToString("\n")
        assertTrue(text, text.contains("Europe/London"))
        assertTrue(text, text.contains("2026-12-02"))
        assertTrue(text, text.contains("15:30"))
    }
}
