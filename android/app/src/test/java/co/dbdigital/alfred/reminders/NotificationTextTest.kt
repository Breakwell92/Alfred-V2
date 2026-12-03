package co.dbdigital.alfred.reminders

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class NotificationTextTest {
    private val today = LocalDate.of(2026, 3, 10)

    @Test fun spokenTime_todayTomorrowAndLater() {
        assertEquals("Today 16:00", NotificationText.spokenTime(LocalDateTime.parse("2026-03-10T16:00"), today))
        assertEquals("Tomorrow 09:05", NotificationText.spokenTime(LocalDateTime.parse("2026-03-11T09:05"), today))
        assertEquals("Saturday 14 March 09:00", NotificationText.spokenTime(LocalDateTime.parse("2026-03-14T09:00"), today))
    }

    @Test fun headsUp_withAndWithoutYear() {
        val date = LocalDate.of(2026, 3, 14)
        assertEquals("Kate's birthday is on Saturday 14 March (turning 40)", NotificationText.headsUp("Kate", date, 1986))
        assertEquals("Kate's birthday is on Saturday 14 March", NotificationText.headsUp("Kate", date, null))
    }

    @Test fun day_andGifts() {
        assertEquals("It's Kate's birthday today.", NotificationText.birthdayToday("Kate"))
        assertNull(NotificationText.giftIdeas(emptyList()))
    }
}
