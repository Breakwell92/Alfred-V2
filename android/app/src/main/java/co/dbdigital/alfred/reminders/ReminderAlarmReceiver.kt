package co.dbdigital.alfred.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Receives the reminder alarms ([ReminderScheduler.EXTRA_KEY] holds the key). Task 7 fills it in. */
class ReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Unit
}
