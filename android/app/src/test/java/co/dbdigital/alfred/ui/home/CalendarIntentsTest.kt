package co.dbdigital.alfred.ui.home

import android.app.Application
import android.content.Intent
import android.provider.CalendarContract
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CalendarIntentsTest {
    @Test
    fun openEventIntentViewsTheEventWithItsTimes() {
        val zone = ZoneId.of("Europe/London")
        val start = ZonedDateTime.of(2026, 12, 4, 13, 0, 0, 0, zone)
        val end = start.plusHours(1)
        val intent = openEventIntent(42, start, end)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("content://com.android.calendar/events/42", intent.data.toString())
        assertEquals(start.toInstant().toEpochMilli(), intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1))
        assertEquals(end.toInstant().toEpochMilli(), intent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, -1))
    }
}
