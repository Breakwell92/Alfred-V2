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

/**
 * [whenLabel] is when it next fires in London time ("Fri 4 Dec · 15:55"), or blank if it can't be shown;
 * [repeatLabel] is the repeat word ("weekly"), or null for a one-off.
 */
data class ReminderRow(
    val id: String,
    val text: String,
    val whenLabel: String,
    val repeatLabel: String?,
    val overdue: Boolean,
)

private val WHEN_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM · HH:mm", Locale.ENGLISH)

/** "Fri 4 Dec · 15:55" in London time, 24-hour. */
fun whenLabel(fireAt: Long): String = WHEN_FORMAT.format(Instant.ofEpochMilli(fireAt).atZone(ALFRED_ZONE))

/** The repeat word the reminder holds ("weekly"), or null for a one-off. */
fun repeatLabel(repeat: String): String? = repeat.trim().takeIf { it.isNotEmpty() && it != "none" }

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
            overdue.map { it.toRow(overdue = true) } + upcoming.map { it.toRow(overdue = false) }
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

    private fun ReminderEntity.toRow(overdue: Boolean) =
        ReminderRow(id, text, runCatching { whenLabel(fireAt) }.getOrDefault(""), repeatLabel(repeat), overdue)
}
