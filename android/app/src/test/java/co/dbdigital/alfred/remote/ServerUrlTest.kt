package co.dbdigital.alfred.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerUrlTest {
    @Test fun serverUrlNormalised() {
        assertEquals("https://mac.tail.ts.net", normaliseServerUrl("mac.tail.ts.net/").getOrThrow())
        assertEquals("https://mac.tail.ts.net", normaliseServerUrl("https://mac.tail.ts.net/mcp").getOrThrow())
        assertTrue(normaliseServerUrl("http://mac.tail.ts.net").isFailure)
    }

    @Test fun trimsAndKeepsPort() {
        assertEquals("https://mac.tail.ts.net:8443", normaliseServerUrl("  https://mac.tail.ts.net:8443//  ").getOrThrow())
    }

    @Test fun allowsPlainHttpForLoopback() {
        assertEquals("http://127.0.0.1:8787", normaliseServerUrl("http://127.0.0.1:8787/mcp").getOrThrow())
        assertEquals("http://localhost:8787", normaliseServerUrl("http://localhost:8787").getOrThrow())
    }

    @Test fun rejectsBlankAndOtherSchemes() {
        assertTrue(normaliseServerUrl("   ").isFailure)
        assertTrue(normaliseServerUrl("ftp://mac.tail.ts.net").isFailure)
    }
}
