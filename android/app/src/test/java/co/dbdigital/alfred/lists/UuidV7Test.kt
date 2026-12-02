package co.dbdigital.alfred.lists

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class UuidV7Test {
    @Test fun hasVersion7VariantAndTimestamp() {
        val ms = 0x0190_1234_5678L
        val id = uuidV7(ms)
        val u = UUID.fromString(id)
        assertEquals(7, u.version())
        assertEquals(2, u.variant())
        assertEquals(ms, u.mostSignificantBits ushr 16)
        assertEquals(id, id.lowercase())
    }

    @Test fun idsAreUniqueAndTimeOrdered() {
        val a = uuidV7(1_000)
        val b = uuidV7(1_000)
        val c = uuidV7(2_000)
        assertNotEquals(a, b)
        assertTrue(a.substring(0, 13) < c.substring(0, 13))
    }
}
