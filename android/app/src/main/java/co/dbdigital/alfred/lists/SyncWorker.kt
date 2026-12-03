package co.dbdigital.alfred.lists

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

/** Runs [SyncEngine.sync] in the background once the network is available. */
@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val engine: SyncEngine,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = when (engine.sync()) {
        SyncResult.Ok, SyncResult.NotConfigured -> Result.success()
        // Auth failures need the user to fix the token; retrying won't help.
        SyncResult.AuthFailed -> Result.failure()
        // Server unreachable (Mac asleep) or push rejected: back off and retry a few times;
        // the next local edit or app open enqueues a fresh job anyway.
        SyncResult.Offline -> if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
    }

    companion object {
        const val UNIQUE_NAME = "alfred-sync"
        const val PERIODIC_UNIQUE_NAME = "alfred-periodic-sync"
        const val PERIODIC_INTERVAL_MINUTES = 30L
        private const val MAX_ATTEMPTS = 5
    }
}

/**
 * Enqueues the unique one-off sync job, waiting for connectivity. A job queued while another
 * is running is appended after it, so an edit made mid-sync still gets its own sync; a failed
 * or cancelled chain is replaced.
 */
class WorkManagerSyncScheduler(private val context: Context) : SyncScheduler {
    override fun enqueue() {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(SyncWorker.UNIQUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }
}

/** Syncs every 30 minutes while the network is up, so reminders made elsewhere reach the phone. KEEP leaves a running schedule alone. */
fun schedulePeriodicSync(context: Context) {
    val request = PeriodicWorkRequestBuilder<SyncWorker>(SyncWorker.PERIODIC_INTERVAL_MINUTES, TimeUnit.MINUTES)
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .build()
    WorkManager.getInstance(context)
        .enqueueUniquePeriodicWork(SyncWorker.PERIODIC_UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
}
