package co.dbdigital.alfred.lists

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/** Runs [ListsRepository.sync] in the background once the network is available. */
@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val repository: ListsRepository,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = when (repository.sync()) {
        SyncResult.Ok, SyncResult.NotConfigured -> Result.success()
        // Auth failures need the user to fix the token; retrying won't help.
        SyncResult.AuthFailed -> Result.failure()
        // Server unreachable (Mac asleep) or push rejected: back off and retry a few times;
        // the next local edit or app open enqueues a fresh job anyway.
        SyncResult.Offline -> if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
    }

    companion object {
        const val UNIQUE_NAME = "alfred-sync"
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
