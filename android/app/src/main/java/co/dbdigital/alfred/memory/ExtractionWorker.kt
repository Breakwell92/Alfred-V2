package co.dbdigital.alfred.memory

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import co.dbdigital.alfred.lists.PendingExtractionDao
import co.dbdigital.alfred.lists.PendingExtractionEntity
import co.dbdigital.alfred.lists.PersonEntity
import co.dbdigital.alfred.llm.LlmError
import co.dbdigital.alfred.llm.Message
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

private const val TAG = "Alfred/Memory"

/** Enqueues the background extraction job. */
fun interface ExtractionScheduler {
    fun enqueue()
}

/**
 * Saves a finished conversation's transcript for extraction (unless [shouldExtract] skips it)
 * and schedules the worker. At most [MAX_PENDING] transcripts wait; the oldest go first.
 */
class ExtractionQueue(
    private val pending: PendingExtractionDao,
    private val scheduler: ExtractionScheduler,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun enqueue(history: List<Message>) {
        if (!shouldExtract(history)) return
        val transcript = extractionTranscript(history)
        if (transcript.isBlank()) return
        pending.insert(PendingExtractionEntity(transcript = transcript, createdAt = clock()))
        pending.keepNewest(MAX_PENDING)
        scheduler.enqueue()
    }

    /** Schedules the worker when transcripts are waiting (app start, or after an API key is saved). */
    suspend fun resume() {
        if (pending.all().isNotEmpty()) scheduler.enqueue()
    }

    companion object {
        const val MAX_PENDING = 20
    }
}

/**
 * Processes the pending transcripts oldest first, after a best-effort sync: extract, apply each fact, request a sync,
 * delete the transcript. A failure counts an attempt; the third failure drops the
 * transcript. Without an API key everything waits, untouched, for a later run.
 */
class ExtractionRunner(
    private val pending: PendingExtractionDao,
    private val extractor: FactExtractor,
    private val memory: MemoryRepository,
    private val requestSync: suspend () -> Unit,
    private val syncNow: suspend () -> Unit,
) {
    enum class Outcome { Done, Retry }

    suspend fun run(): Outcome {
        var retry = false
        val rows = pending.all()
        if (rows.isEmpty()) return Outcome.Done
        syncFirst()
        for (row in rows) {
            try {
                val (existing, people) = memory.snapshot()
                apply(row, extractor.extract(row.transcript, existing, people), people)
            } catch (e: CancellationException) {
                throw e
            } catch (e: LlmError.MissingApiKey) {
                Log.i(TAG, "No API key yet; transcripts wait for extraction")
                return Outcome.Done
            } catch (e: Exception) {
                // Any failure for this row (the call, the reply, or writing it) counts against
                // this row only, so one bad transcript can't block the rest.
                if (failed(row, e)) retry = true
            }
        }
        return if (retry) Outcome.Retry else Outcome.Done
    }

    /**
     * Best effort: pulls what the conversation's own tool calls saved (and pushes local edits)
     * before the snapshot, so extraction sees them and doesn't race the post-conversation sync.
     */
    private suspend fun syncFirst() {
        try {
            syncNow()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "Sync before extraction failed (${e::class.simpleName}); extracting anyway")
        }
    }

    /** Records a failed attempt; true when the transcript is kept for another try. */
    private suspend fun failed(row: PendingExtractionEntity, e: Exception): Boolean {
        val attempts = row.attempts + 1
        val reason = e::class.simpleName
        return if (attempts >= MAX_ATTEMPTS) {
            pending.delete(row.id)
            Log.w(TAG, "Extraction dropped transcript ${row.id} after $attempts failed attempts ($reason)")
            false
        } else {
            pending.incrementAttempts(row.id)
            Log.w(TAG, "Extraction attempt $attempts failed for transcript ${row.id} ($reason)")
            true
        }
    }

    private suspend fun apply(
        row: PendingExtractionEntity,
        facts: List<ExtractedFact>,
        people: List<PersonEntity>,
    ) {
        val changed = mutableListOf<String>()
        for (fact in facts) {
            if (belongsInPeople(fact, people)) {
                Log.i(TAG, "Skipped ${normaliseKey(fact.key)}: People holds that")
                continue
            }
            val outcome = try {
                memory.upsertExtracted(fact.key, fact.value, matchPerson(fact.person, people))
            } catch (e: IllegalArgumentException) {
                // A key with no letters or digits: skip that fact, keep the rest.
                Log.w(TAG, "Skipped an extracted fact with an unusable key")
                continue
            }
            if (outcome != ExtractOutcome.Unchanged) changed += "${normaliseKey(fact.key)} (${outcome.name.lowercase()})"
        }
        requestSync()
        // Deleted last: if anything above throws, the row stays and the attempt is counted
        // (re-applying the same facts later changes nothing).
        pending.delete(row.id)
        Log.i(TAG, if (changed.isEmpty()) "Extraction found nothing new" else "Extracted: ${changed.joinToString()}")
    }

    companion object {
        const val MAX_ATTEMPTS = 3
    }
}

/** Runs [ExtractionRunner] in the background once the network is available. */
@HiltWorker
class ExtractionWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val runner: ExtractionRunner,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = when (runner.run()) {
        ExtractionRunner.Outcome.Done -> Result.success()
        ExtractionRunner.Outcome.Retry -> Result.retry()
    }

    companion object {
        const val UNIQUE_NAME = "alfred-extract"
    }
}

/**
 * Enqueues the unique extraction job, waiting for connectivity, with exponential backoff. A
 * job queued while one runs is appended, so a transcript saved mid-run is still picked up.
 */
class WorkManagerExtractionScheduler(private val context: Context) : ExtractionScheduler {
    override fun enqueue() {
        val request = OneTimeWorkRequestBuilder<ExtractionWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, WorkRequest.DEFAULT_BACKOFF_DELAY_MILLIS, TimeUnit.MILLISECONDS)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(ExtractionWorker.UNIQUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }
}
