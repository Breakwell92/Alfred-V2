package co.dbdigital.alfred.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import co.dbdigital.alfred.lists.PersonEntity
import co.dbdigital.alfred.people.PeopleRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Duration
import java.time.Instant

/** Where alarms are set; [AndroidAlarms] in the app, a fake in tests. */
interface Alarms {
    fun set(planned: Planned)
    fun cancel(key: String)
}

/** The keys that have an alarm set, so ones no longer planned can be cancelled. */
interface PlannedKeys {
    fun load(): Set<String>
    fun save(keys: Set<String>)
}

/**
 * Plans every reminder and birthday notification and keeps the alarms in step with the plan.
 * Anything already due goes to [onDueNow] (Task 7 wires that to showing the notification).
 * [headsUpDays] supplies the birthday heads-up setting.
 */
class ReminderScheduler(
    private val reminders: ReminderRepository,
    private val people: PeopleRepository,
    private val alarms: Alarms,
    private val plannedKeys: PlannedKeys,
    private val headsUpDays: suspend () -> Int = { 7 },
    private val onDueNow: suspend (key: String) -> Unit = {},
    private val clock: () -> Instant = Instant::now,
) {
    private val lock = Mutex()

    suspend fun rescheduleAll() = lock.withLock {
        val liveReminders = reminders.live.first()
        val livePeople: List<PersonEntity> = people.people().first()
        val now = clock()
        val keys = (liveReminders.map { reminderKey(it.id, it.fireAt) }).toSet()
        val plan = SchedulePlanner.plan(
            reminders = liveReminders,
            people = livePeople,
            notified = keys.filterTo(HashSet()) { reminders.wasNotified(it) } + notifiedBirthdayKeys(livePeople, now),
            birthdaySnoozes = reminders.birthdaySnoozes(),
            now = now,
            headsUpDays = headsUpDays(),
        )
        // Only the next few weeks get alarms (Android caps an app at 500); reschedules run at
        // least every 30 minutes, so later ones are set as they come into range.
        val horizon = now.plus(ALARM_HORIZON)
        val soon = plan.future.filter { it.at <= horizon }
        val wanted = soon.map { it.key }.toSet()
        for (stale in plannedKeys.load() - wanted) alarms.cancel(stale)
        for (planned in soon) {
            try {
                alarms.set(planned)
            } catch (e: IllegalStateException) {
                Log.w("Alfred/Reminders", "Couldn't set the alarm for ${planned.key}", e)
            }
        }
        plannedKeys.save(wanted)
        for (planned in plan.dueNow) onDueNow(planned.key)
    }

    /** Re-plans whenever reminders or people change (settling for 500 ms first). */
    @OptIn(FlowPreview::class)
    fun observe(scope: CoroutineScope) {
        combine(reminders.live, people.people()) { r, p -> r to p }
            .debounce(500)
            .onEach {
                try {
                    rescheduleAll()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("Alfred/Reminders", "Couldn't reschedule", e)
                }
            }
            .launchIn(scope)
    }

    private suspend fun notifiedBirthdayKeys(people: List<PersonEntity>, now: Instant): Set<String> {
        val today = now.atZone(ALFRED_ZONE).toLocalDate()
        val out = HashSet<String>()
        for (p in people) {
            val month = p.birthdayMonth ?: continue
            val day = p.birthdayDay ?: continue
            val date = nextBirthday(month, day, today)
            for (kind in BirthdayKind.values()) {
                val key = birthdayKey(p.id, date, kind)
                if (reminders.wasNotified(key)) out += key
            }
        }
        return out
    }

    companion object {
        const val EXTRA_KEY = "key"

        /** How far ahead alarms are set. */
        val ALARM_HORIZON: Duration = Duration.ofDays(35)
    }
}

/**
 * Sets an exact alarm when [canExact]; otherwise, or when exact access was revoked since the
 * check (SecurityException), an inexact one, so one alarm never aborts a whole reschedule.
 */
internal fun setExactOrFallBack(canExact: Boolean, exact: () -> Unit, inexact: () -> Unit) {
    if (canExact) {
        try {
            exact()
            return
        } catch (e: SecurityException) {
            Log.w("Alfred/Reminders", "Exact alarms revoked; using an inexact alarm", e)
        }
    }
    inexact()
}

/**
 * Gives each key's intents their own identity: extras aren't part of a PendingIntent's identity
 * and request codes from hashCode can collide, but the data URI is compared in full.
 */
internal fun keyUri(key: String): Uri = Uri.fromParts("alfred", key, null)

/** [Alarms] on the system AlarmManager; falls back to an inexact alarm without exact-alarm access. */
class AndroidAlarms(private val context: Context) : Alarms {
    private val manager = context.getSystemService(AlarmManager::class.java)

    override fun set(planned: Planned) {
        val pending = pendingIntent(planned.key, create = true) ?: return
        val atMillis = planned.at.toEpochMilli()
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
        setExactOrFallBack(
            canExact,
            exact = { manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pending) },
            inexact = { manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pending) },
        )
    }

    override fun cancel(key: String) {
        pendingIntent(key, create = false)?.let {
            manager.cancel(it)
            it.cancel()
        }
    }

    private fun pendingIntent(key: String, create: Boolean): PendingIntent? {
        val intent = Intent(context, ReminderAlarmReceiver::class.java)
            .setData(keyUri(key))
            .putExtra(ReminderScheduler.EXTRA_KEY, key)
        val flags = PendingIntent.FLAG_IMMUTABLE or
            if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE
        return PendingIntent.getBroadcast(context, 0, intent, flags)
    }
}

/** [PlannedKeys] in a small SharedPreferences file. */
class PrefsPlannedKeys(context: Context) : PlannedKeys {
    private val prefs = context.getSharedPreferences("reminder_alarms", Context.MODE_PRIVATE)

    override fun load(): Set<String> = prefs.getStringSet(KEYS, emptySet()).orEmpty().toSet()

    override fun save(keys: Set<String>) {
        prefs.edit().putStringSet(KEYS, keys).apply()
    }

    private companion object {
        const val KEYS = "keys"
    }
}
