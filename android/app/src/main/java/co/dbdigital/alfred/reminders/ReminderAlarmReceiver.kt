package co.dbdigital.alfred.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import co.dbdigital.alfred.di.ApplicationScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Receives the reminder alarms ([ReminderScheduler.EXTRA_KEY] holds the key) and shows the notification. */
@AndroidEntryPoint
class ReminderAlarmReceiver : BroadcastReceiver() {
    @Inject lateinit var handler: FireHandler
    @Inject lateinit var scheduler: ReminderScheduler
    @Inject @field:ApplicationScope lateinit var scope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.getStringExtra(ReminderScheduler.EXTRA_KEY) ?: return
        val pending = goAsync()
        scope.launch {
            try {
                handler.onFire(key)
                scheduler.rescheduleAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Alfred/Reminders", "Couldn't fire $key", e)
            } finally {
                pending.finish()
            }
        }
    }
}
