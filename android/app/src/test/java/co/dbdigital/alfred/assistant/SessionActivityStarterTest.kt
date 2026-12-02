package co.dbdigital.alfred.assistant

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionActivityStarterTest {
    private val intent = Intent()

    @Test
    fun `returns false when no session is set`() {
        assertFalse(SessionActivityStarter().start(intent))
    }

    @Test
    fun `delegates to the registered starter`() {
        val holder = SessionActivityStarter()
        val started = mutableListOf<Intent>()
        holder.set { started += it }

        assertTrue(holder.start(intent))
        assertEquals(1, started.size)
        assertSame(intent, started.single())
    }

    @Test
    fun `returns false after clear`() {
        val holder = SessionActivityStarter()
        holder.set { }
        holder.clear()
        assertFalse(holder.start(intent))
    }

    @Test
    fun `clear with a stale owner keeps the newer registration`() {
        val holder = SessionActivityStarter()
        val old: (Intent) -> Unit = { }
        var newCalls = 0
        val new: (Intent) -> Unit = { newCalls++ }
        holder.set(old)
        holder.set(new)
        holder.clear(old)

        assertTrue(holder.start(intent))
        assertEquals(1, newCalls)
    }

    @Test
    fun returnsFalseWhenStarterThrows() {
        val holder = SessionActivityStarter()
        holder.set { throw IllegalStateException("session not showing") }
        assertFalse(holder.start(intent))
    }
}
