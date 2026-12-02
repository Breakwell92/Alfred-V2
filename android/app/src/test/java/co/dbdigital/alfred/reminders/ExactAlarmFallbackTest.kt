package co.dbdigital.alfred.reminders

import org.junit.Assert.assertEquals
import org.junit.Test

class ExactAlarmFallbackTest {
    private fun run(canExact: Boolean, exactThrows: Boolean = false): List<String> {
        val calls = mutableListOf<String>()
        setExactOrFallBack(
            canExact,
            exact = { calls += "exact"; if (exactThrows) throw SecurityException("revoked") },
            inexact = { calls += "inexact" },
        )
        return calls
    }

    @Test fun exact_whenAllowed() = assertEquals(listOf("exact"), run(canExact = true))

    @Test fun inexact_whenNotAllowed() = assertEquals(listOf("inexact"), run(canExact = false))

    @Test fun inexact_whenRevokedMidCall() = assertEquals(listOf("exact", "inexact"), run(canExact = true, exactThrows = true))
}
