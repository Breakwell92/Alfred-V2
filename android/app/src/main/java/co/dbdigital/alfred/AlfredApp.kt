package co.dbdigital.alfred

import android.app.Application
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import co.dbdigital.alfred.di.ApplicationScope
import co.dbdigital.alfred.lists.schedulePeriodicSync
import co.dbdigital.alfred.memory.ExtractionQueue
import co.dbdigital.alfred.reminders.ReminderNotifier
import co.dbdigital.alfred.reminders.ReminderScheduler
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class AlfredApp : Application(), Configuration.Provider {
    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var extraction: ExtractionQueue
    @Inject lateinit var reminderScheduler: ReminderScheduler
    @Inject @field:ApplicationScope lateinit var appScope: CoroutineScope

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    override fun onCreate() {
        super.onCreate()
        ReminderNotifier.createChannels(this)
        reminderScheduler.observe(appScope)
        schedulePeriodicSync(this)
        // Transcripts saved before the process died, or kept while no API key was set.
        appScope.launch {
            try {
                extraction.resume()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Alfred/Memory", "Couldn't resume extraction", e)
            }
        }
    }
}
