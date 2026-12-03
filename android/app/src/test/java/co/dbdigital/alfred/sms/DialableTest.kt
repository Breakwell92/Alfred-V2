package co.dbdigital.alfred.sms

import org.junit.Assert.assertEquals
import org.junit.Test

class DialableTest {
    @Test fun keepsDigitsAndLeadingPlus() {
        assertEquals("07700900123", dialable("07700 900123"))
        assertEquals("+447700900999", dialable("+44 (7700) 900-999"))
        assertEquals("60060", dialable("60060"))
    }

    @Test fun dropsTrunkZeroAfterCountryCode() {
        assertEquals("+447700900123", dialable("+44 (0)7700 900123"))
        assertEquals("+447700900123", dialable("+44 ( 0 ) 7700 900123"))
        assertEquals("+447700900123", dialable("+44(0)7700900123"))
    }

    @Test fun cutsExtensionsAndPauses() {
        listOf(
            "01632 960009;12", "01632 960009,12", "01632 960009p12", "01632 960009P12", "01632 960009w12",
            "01632 960009 x12", "01632 960009 ext 12", "01632 960009 Ext. 12",
        ).forEach { assertEquals(it, "01632960009", dialable(it)) }
    }
}
