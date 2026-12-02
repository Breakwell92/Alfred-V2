package co.dbdigital.alfred.ui.reminders

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.dbdigital.alfred.reminders.ALFRED_ZONE
import co.dbdigital.alfred.reminders.ReminderEntity
import co.dbdigital.alfred.reminders.ReminderRepository
import co.dbdigital.alfred.reminders.nextOccurrence
import co.dbdigital.alfred.reminders.toInstant
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject

const val NO_REMINDERS_MESSAGE = "No reminders. Ask Alfred to remind you of something."

/** [whenLabel] is when it next fires in London time; [repeatLabel] is null for a one-off. */
data class ReminderRow(
    val id: String,
    val text: String,
    val whenLabel: String,
    val repeatLabel: String?,
    val overdue: Boolean,
)

private val DAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM", Locale.UK)
private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

/** "Today 09:00", "Tomorrow 16:00" or "Sat 14 Mar 09:00", in London time. */
fun whenLabel(fireAt: Long, now: Instant): String {
    val at = Instant.ofEpochMilli(fireAt).atZone(ALFRED_ZONE)
    val today = now.atZone(ALFRED_ZONE).toLocalDate()
    val day = when (at.toLocalDate()) {
        today -> "Today"
        today.plusDays(1) -> "Tomorrow"
        else -> DAY_FORMAT.format(at)
    }
    return "$day ${TIME_FORMAT.format(at)}"
}

fun repeatLabel(repeat: String): String? = when (repeat) {
    "daily" -> "Daily"
    "weekly" -> "Weekly"
    "monthly" -> "Monthly"
    "yearly" -> "Yearly"
    else -> null
}

@HiltViewModel
class RemindersViewModel(
    private val repo: ReminderRepository,
    private val clock: () -> Instant,
) : ViewModel() {
    @Inject constructor(repo: ReminderRepository) : this(repo, Instant::now)

    /** Live reminders, overdue ones first, each group soonest first. */
    val rows: StateFlow<List<ReminderRow>> = repo.live
        .map { list ->
            val now = clock()
            val (overdue, upcoming) = list.partition { it.fireAt <= now.toEpochMilli() }
            overdue.map { it.toRow(now, overdue = true) } + upcoming.map { it.toRow(now, overdue = false) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** A one-off is done; a repeating one skips to its next occurrence. */
    fun tap(id: String) {
        viewModelScope.launch {
            val r = repo.get(id) ?: return@launch
            if (r.repeat == "none") {
                repo.markDone(id, clock())
                return@launch
            }
            val due = LocalDateTime.parse(r.dueLocal)
            // Strictly after both now and the current occurrence, so a not-yet-due one skips too.
            val after = maxOf(clock(), toInstant(due))
            val next = nextOccurrence(LocalDateTime.parse(r.anchorLocal), due, r.repeat, after) ?: return@launch
            repo.advance(id, next, toInstant(next))
        }
    }

    fun cancel(id: String) {
        viewModelScope.launch { repo.cancel(id) }
    }

    private fun ReminderEntity.toRow(now: Instant, overdue: Boolean) =
        ReminderRow(id, text, whenLabel(fireAt, now), repeatLabel(repeat), overdue)
}
