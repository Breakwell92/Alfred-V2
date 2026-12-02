package co.dbdigital.alfred.tools.local.alarm

import android.content.Intent
import android.provider.AlarmClock
import java.time.DayOfWeek
import java.util.Calendar

private fun DayOfWeek.toCalendarDay(): Int = when (this) {
    DayOfWeek.MONDAY -> Calendar.MONDAY
    DayOfWeek.TUESDAY -> Calendar.TUESDAY
    DayOfWeek.WEDNESDAY -> Calendar.WEDNESDAY
    DayOfWeek.THURSDAY -> Calendar.THURSDAY
    DayOfWeek.FRIDAY -> Calendar.FRIDAY
    DayOfWeek.SATURDAY -> Calendar.SATURDAY
    DayOfWeek.SUNDAY -> Calendar.SUNDAY
}

fun AlarmRequest.toIntent(): Intent =
    Intent(AlarmClock.ACTION_SET_ALARM).apply {
        putExtra(AlarmClock.EXTRA_HOUR, hour)
        putExtra(AlarmClock.EXTRA_MINUTES, minute)
        label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        if (days.isNotEmpty()) {
            putExtra(AlarmClock.EXTRA_DAYS, ArrayList(days.map { it.toCalendarDay() }))
        }
        putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

fun showAlarmsIntent(): Intent =
    Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
