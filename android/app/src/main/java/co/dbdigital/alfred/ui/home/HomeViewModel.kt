package co.dbdigital.alfred.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.dbdigital.alfred.data.SettingsRepository
import co.dbdigital.alfred.lists.ListsRepository
import co.dbdigital.alfred.memory.MemoryRepository
import co.dbdigital.alfred.people.PeopleRepository
import co.dbdigital.alfred.reminders.ReminderRepository
import co.dbdigital.alfred.tools.local.calendar.CalendarGateway
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject

private val clockTime = DateTimeFormatter.ofPattern("HH:mm", Locale.UK)

fun hhmm(t: ZonedDateTime): String = t.format(clockTime)

data class NextUpUi(
    val event: CalEvent,
    val countdown: String,
    /** "16:00 – 16:30 · location", the location left out when there is none. */
    val detail: String,
    val videoLink: String?,
    /** When "Remind me" would fire, or null when that moment has passed. */
    val remindAt: ZonedDateTime?,
)

data class HomeUi(
    val date: String,
    val greeting: String,
    val nextUp: NextUpUi?,
    val today: List<TodayEntry>,
    val openTodos: Int,
    val birthday: UpcomingBirthday?,
    val factCount: Int,
    val remindersToday: Int,
)

private data class Counts(val openTodos: Int, val birthday: UpcomingBirthday?, val factCount: Int)

@HiltViewModel
class HomeViewModel @Inject constructor(
    settings: SettingsRepository,
    private val lists: ListsRepository,
    people: PeopleRepository,
    memory: MemoryRepository,
    reminders: ReminderRepository,
    private val calendar: CalendarGateway,
    private val remindMe: RemindMe,
    private val clock: Clock,
) : ViewModel() {
    val apiKeySet: StateFlow<Boolean> = settings.settings
        .map { !it.apiKey.isNullOrBlank() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val serverConfigured: StateFlow<Boolean> = settings.settings
        .map { !it.serverUrl.isNullOrBlank() && !it.serverToken.isNullOrBlank() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val canRemind: StateFlow<Boolean> = remindMe.available()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val _reminding = MutableStateFlow(false)

    /** True while a "Remind me" call is in flight. */
    val reminding: StateFlow<Boolean> = _reminding.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)

    /** One-off messages for a snackbar. */
    val messages: Flow<String> = _messages.receiveAsFlow()

    /** Today's and tomorrow's events; empty without calendar permission. Re-read by [refreshCalendar]. */
    private val events = MutableStateFlow<List<CalEvent>>(emptyList())

    /** The current time, again at the start of every minute while someone is watching. */
    private val minutes: Flow<ZonedDateTime> = flow {
        while (true) {
            val now = ZonedDateTime.now(clock)
            emit(now)
            delay(60_000L - (now.second * 1_000L + now.nano / 1_000_000L))
        }
    }.shareIn(viewModelScope, SharingStarted.WhileSubscribed(), replay = 1)

    private val counts: Flow<Counts> = combine(lists.lists(), people.people(), memory.facts(), minutes) { l, p, f, now ->
        Counts(l.sumOf { it.openCount }, upcomingBirthdays(p, now.toLocalDate(), 1).firstOrNull(), f.size)
    }

    val ui: StateFlow<HomeUi?> = combine(
        minutes, events, reminders.live, settings.settings, counts,
    ) { now, events, reminderRows, s, counts ->
        val today = now.toLocalDate()
        val dayStart = today.atStartOfDay(now.zone).toInstant().toEpochMilli()
        val dayEnd = today.plusDays(1).atStartOfDay(now.zone).toInstant().toEpochMilli()
        val todaysReminders = reminderRows
            .filter { it.fireAt in dayStart until dayEnd }
            .map { ReminderInput(it.id, it.text, Instant.ofEpochMilli(it.fireAt).atZone(now.zone)) }
        HomeUi(
            date = dateHeader(today),
            greeting = greeting(now.toLocalTime(), s.userName),
            nextUp = nextUp(events, now)?.let { nextUpUi(it, now) },
            today = todayTimeline(events.filter { it.overlapsDay(today, now.zone) }, todaysReminders, now),
            openTodos = counts.openTodos,
            birthday = counts.birthday,
            factCount = counts.factCount,
            remindersToday = todaysReminders.size,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private fun nextUpUi(event: CalEvent, now: ZonedDateTime): NextUpUi {
        val range = "${hhmm(event.start.withZoneSameInstant(now.zone))} – ${hhmm(event.end.withZoneSameInstant(now.zone))}"
        val location = event.location?.trim()?.takeIf { it.isNotEmpty() }
        return NextUpUi(
            event = event,
            countdown = countdownText(event.start, now),
            detail = if (location == null) range else "$range · $location",
            videoLink = findVideoLink(event.location, event.description),
            remindAt = remindAt(event.start, now),
        )
    }

    private var syncJob: Job? = null

    /**
     * Re-reads the calendar and syncs with the server, so the counts and the re-planned reminder
     * alarms are fresh. Called when Home opens and whenever it resumes; a call while a sync is
     * still running is dropped.
     */
    fun refresh() {
        refreshCalendar()
        if (syncJob?.isActive == true) return
        syncJob = viewModelScope.launch { lists.sync() }
    }

    /** Re-reads today's and tomorrow's events; without calendar permission there are none. */
    fun refreshCalendar() {
        viewModelScope.launch {
            val now = ZonedDateTime.now(clock)
            val from = now.toLocalDate().atStartOfDay(now.zone).toInstant()
            val to = now.toLocalDate().plusDays(2).atStartOfDay(now.zone).toInstant()
            events.value = try {
                calendar.instances(from, to).map { it.toCalEvent() }
            } catch (e: SecurityException) {
                emptyList()
            }
        }
    }

    /** Sets a reminder for [event] at [at] through the server, then reports how it went. */
    fun remind(event: CalEvent, at: ZonedDateTime) {
        if (_reminding.value) return
        _reminding.value = true
        viewModelScope.launch {
            val ok = try {
                remindMe.create(event.title, at)
            } finally {
                _reminding.value = false
            }
            _messages.send(if (ok) "Reminder set for ${hhmm(at)}" else "Couldn't set the reminder")
        }
    }
}
