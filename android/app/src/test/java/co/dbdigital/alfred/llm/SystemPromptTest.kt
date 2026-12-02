package co.dbdigital.alfred.llm

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemPromptTest {
    @Test
    fun dynamicIncludesDateTimeAndZone() {
        val text = SystemPrompt.dynamic(ZonedDateTime.of(2026, 3, 29, 9, 5, 0, 0, ZoneId.of("Europe/London")))
        assertTrue(text, text.contains("Sunday 29 March 2026"))
        assertTrue(text, text.contains("09:05"))
        assertTrue(text, text.contains("Europe/London"))
    }

    @Test
    fun dynamicAddsUnavailableLine() {
        val now = ZonedDateTime.of(2026, 3, 29, 9, 5, 0, 0, ZoneId.of("Europe/London"))
        val line = "Your list tools are unavailable right now: the Alfred server can't be reached; " +
            "check Tailscale is on and the Mac is awake."
        assertFalse(SystemPrompt.dynamic(now).contains("unavailable"))
        assertFalse(SystemPrompt.dynamic(now, remoteUnavailable = false).contains("unavailable"))
        val text = SystemPrompt.dynamic(now, remoteUnavailable = true)
        assertTrue(text, text.startsWith(SystemPrompt.dynamic(now)))
        assertTrue(text, text.endsWith(line))
    }

    @Test
    fun staticTellsAlfredNotToSaySir() {
        val text = SystemPrompt.STATIC
        assertTrue(text, text.contains("Never call him \"sir\""))
        assertFalse(text, text.contains("butler"))
    }

    @Test
    fun staticHasNoTimestamp() {
        assertFalse(Regex("\\d{2}:\\d{2}").containsMatchIn(SystemPrompt.STATIC))
    }
}
