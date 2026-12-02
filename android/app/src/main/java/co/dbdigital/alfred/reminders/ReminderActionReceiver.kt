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

/** The Done and Snooze 1 hour buttons on a notification. */
@AndroidEntryPoint
class ReminderActionReceiver : BroadcastReceiver() {
    @Inject lateinit var handler: FireHandler
    @Inject lateinit var scheduler: ReminderScheduler
    @Inject @field:ApplicationScope lateinit var scope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.getStringExtra(ReminderScheduler.EXTRA_KEY) ?: return
        val action = intent.action
        val pending = goAsync()
        scope.launch {
            try {
                when (action) {
                    ACTION_DONE -> handler.onDone(key)
                    ACTION_SNOOZE -> handler.onSnooze(key)
                }
                scheduler.rescheduleAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Alfred/Reminders", "Couldn't handle $action for $key", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_DONE = "co.dbdigital.alfred.reminders.DONE"
        const val ACTION_SNOOZE = "co.dbdigital.alfred.reminders.SNOOZE"
    }
}
