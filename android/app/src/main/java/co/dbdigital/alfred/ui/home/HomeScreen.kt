package co.dbdigital.alfred.ui.home

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Cake
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.dbdigital.alfred.ui.components.AlfredCard
import co.dbdigital.alfred.ui.components.GlanceTile
import co.dbdigital.alfred.ui.components.PrimaryButton
import co.dbdigital.alfred.ui.components.SecondaryButton
import co.dbdigital.alfred.ui.components.SectionHeader
import co.dbdigital.alfred.ui.components.SectionLabel
import co.dbdigital.alfred.ui.theme.AlfredTheme
import co.dbdigital.alfred.ui.theme.SpaceGrotesk
import co.dbdigital.alfred.ui.tools.AutoAskNotifications
import co.dbdigital.alfred.ui.tools.rememberDeviceSetupState
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

@Composable
fun HomeScreen(
    onOpenTools: () -> Unit,
    onOpenLists: () -> Unit,
    onOpenPeople: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenReminders: () -> Unit,
    onOpenPerson: (String) -> Unit,
    onMessage: (String) -> Unit,
    vm: HomeViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val ui by vm.ui.collectAsStateWithLifecycle()
    val apiKeySet by vm.apiKeySet.collectAsStateWithLifecycle()
    val serverConfigured by vm.serverConfigured.collectAsStateWithLifecycle()
    val canRemind by vm.canRemind.collectAsStateWithLifecycle()
    val reminding by vm.reminding.collectAsStateWithLifecycle()
    val setup = rememberDeviceSetupState()
    AutoAskNotifications(setup)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }

    val showMessage by rememberUpdatedState(onMessage)
    LaunchedEffect(vm) { vm.messages.collect { showMessage(it) } }

    val loaded = ui ?: return
    val status = setup.status(apiKeySet, serverConfigured)
    HomeContent(
        ui = loaded,
        setupStepsLeft = if (status.complete) 0 else status.stepsLeft,
        canRemind = canRemind && !reminding,
        onOpenTools = onOpenTools,
        onOpenLists = onOpenLists,
        onOpenPeople = onOpenPeople,
        onOpenMemory = onOpenMemory,
        onOpenReminders = onOpenReminders,
        onOpenPerson = onOpenPerson,
        onPrimary = { next ->
            val opened = if (next.videoLink != null) {
                context.tryStart(Intent(Intent.ACTION_VIEW, Uri.parse(next.videoLink)))
            } else {
                context.tryStart(openEventIntent(next.event.id, next.event.start, next.event.end))
            }
            if (!opened) onMessage("No app here can open that.")
        },
        onRemind = { next -> next.remindAt?.let { vm.remind(next.event, it) } },
    )
}

private fun Context.tryStart(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
}

@Composable
fun HomeContent(
    ui: HomeUi,
    setupStepsLeft: Int,
    canRemind: Boolean,
    onOpenTools: () -> Unit,
    onOpenLists: () -> Unit,
    onOpenPeople: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenReminders: () -> Unit,
    onOpenPerson: (String) -> Unit,
    onPrimary: (NextUpUi) -> Unit,
    onRemind: (NextUpUi) -> Unit,
) {
    Column(
        Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Header(ui.date, ui.greeting, onOpenTools)
        if (setupStepsLeft > 0) FinishSetupCard(setupStepsLeft, onOpenTools)
        ui.nextUp?.let { NextUpCard(it, canRemind, onPrimary, onRemind) }
        TodaySection(ui.today, onOpenReminders)
        Tiles(ui, onOpenLists, onOpenPeople, onOpenMemory, onOpenReminders, onOpenPerson)
    }
}

@Composable
private fun Header(date: String, greeting: String, onOpenTools: () -> Unit) {
    val colors = AlfredTheme.colors
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(date, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
            Text(
                greeting,
                style = MaterialTheme.typography.headlineMedium.copy(letterSpacing = (-0.02).em),
                color = colors.text,
            )
        }
        Surface(
            onClick = onOpenTools,
            modifier = Modifier.size(44.dp),
            shape = CircleShape,
            color = colors.surface2,
            border = BorderStroke(1.dp, colors.hairline),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Outlined.Tune,
                    contentDescription = "Tools and settings",
                    tint = colors.text,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun FinishSetupCard(stepsLeft: Int, onOpenTools: () -> Unit) {
    val colors = AlfredTheme.colors
    AlfredCard(Modifier.fillMaxWidth(), highlighted = true, onClick = onOpenTools) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Finish setting up", style = MaterialTheme.typography.titleMedium, color = colors.text)
                Text(
                    if (stepsLeft == 1) "1 step left" else "$stepsLeft steps left",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
            }
            Icon(
                Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.textMuted,
            )
        }
    }
}

@Composable
private fun NextUpCard(
    next: NextUpUi,
    canRemind: Boolean,
    onPrimary: (NextUpUi) -> Unit,
    onRemind: (NextUpUi) -> Unit,
) {
    val colors = AlfredTheme.colors
    AlfredCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Next up", Modifier.weight(1f), live = true)
            Text(next.countdown, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                next.event.title,
                style = MaterialTheme.typography.titleLarge.copy(letterSpacing = (-0.01).em),
                color = colors.text,
            )
            Text(next.detail, style = MaterialTheme.typography.bodyMedium, color = colors.textMuted)
        }
        // The primary button keeps its natural width so "Remind me at 15:55" gets the rest and stays on one
        // line; both buttons share the taller height if a large font scale still wraps one.
        val at = next.remindAt
        val showRemind = at != null && canRemind
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PrimaryButton(
                if (next.videoLink != null) "Join call" else "Open",
                onClick = { onPrimary(next) },
                modifier = (if (showRemind) Modifier else Modifier.weight(1f)).fillMaxHeight(),
            )
            if (showRemind) {
                SecondaryButton(
                    "Remind me at ${hhmm(at!!)}",
                    onClick = { onRemind(next) },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }
    }
}

@Composable
private fun TodaySection(entries: List<TodayEntry>, onOpenReminders: () -> Unit) {
    val colors = AlfredTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionHeader("Today", action = "See all reminders", onAction = onOpenReminders)
        if (entries.isEmpty()) {
            Text("Nothing else today.", style = MaterialTheme.typography.bodyMedium, color = colors.textMuted)
        }
        val accent = accentIndex(entries)
        entries.forEachIndexed { i, entry -> TimelineRow(entry, accent = i == accent) }
    }
}

private val TodayEntry.state: EntryState
    get() = when (this) {
        is TodayEntry.Event -> state
        is TodayEntry.Reminder -> state
    }

@Composable
private fun TimelineRow(entry: TodayEntry, accent: Boolean) {
    val colors = AlfredTheme.colors
    val past = entry.state == EntryState.PAST
    val (time, title, trailing) = when (entry) {
        is TodayEntry.Event -> if (entry.event.allDay) {
            Triple("", entry.event.title, "All day")
        } else {
            Triple(hhmm(entry.event.start), entry.event.title, durationText(entry.event.start, entry.event.end))
        }
        is TodayEntry.Reminder -> Triple(hhmm(entry.at), entry.text, "Reminder")
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 40.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            time,
            modifier = Modifier.widthIn(min = 44.dp),
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = SpaceGrotesk, fontSize = 14.sp),
            color = if (past) colors.textFaint else colors.text,
            maxLines = 1,
        )
        val dot = Modifier.size(8.dp)
        Box(
            if (accent) dot.background(colors.accent, CircleShape)
            else dot.border(1.5.dp, colors.textFaint, CircleShape),
        )
        Text(
            title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge.copy(
                textDecoration = if (past) TextDecoration.LineThrough else TextDecoration.None,
            ),
            color = if (past) colors.textFaint else colors.text,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(trailing, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Normal), color = colors.textMuted)
    }
}

@Composable
private fun Tiles(
    ui: HomeUi,
    onOpenLists: () -> Unit,
    onOpenPeople: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenReminders: () -> Unit,
    onOpenPerson: (String) -> Unit,
) {
    val tile = Modifier.fillMaxHeight()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GlanceTile(
                Icons.Outlined.CheckCircle,
                ui.openTodos.toString(),
                if (ui.openTodos == 1) "open to-do" else "open to-dos",
                onClick = onOpenLists,
                modifier = tile.weight(1f),
            )
            val birthday = ui.birthday
            GlanceTile(
                Icons.Outlined.Cake,
                if (birthday == null) "–" else daysText(birthday.days),
                if (birthday == null) "No birthdays" else birthdayLabel(birthday),
                onClick = { if (birthday == null) onOpenPeople() else onOpenPerson(birthday.personId) },
                modifier = tile.weight(1f),
            )
        }
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GlanceTile(
                Icons.Outlined.Psychology,
                ui.factCount.toString(),
                if (ui.factCount == 1) "fact stored" else "facts stored",
                onClick = onOpenMemory,
                modifier = tile.weight(1f),
            )
            GlanceTile(
                Icons.Outlined.Notifications,
                ui.remindersToday.toString(),
                if (ui.remindersToday == 1) "reminder today" else "reminders today",
                onClick = onOpenReminders,
                modifier = tile.weight(1f),
            )
        }
    }
}

@Preview(backgroundColor = 0xFF0A0B0A, showBackground = true, heightDp = 1100)
@Composable
private fun HomeContentPreview() {
    val zone = ZoneId.of("Europe/London")
    fun at(h: Int, m: Int) = ZonedDateTime.of(2026, 12, 4, h, m, 0, 0, zone)
    val review = CalEvent(1, "Design review", at(16, 0), at(16, 30), "Google Meet", "https://meet.google.com/abc", false)
    val ui = HomeUi(
        date = dateHeader(LocalDate.of(2026, 12, 4)),
        greeting = "Good afternoon, Dan",
        nextUp = NextUpUi(review, "in 38 min", "16:00 – 16:30 · Google Meet", "https://meet.google.com/abc", at(15, 55)),
        today = listOf(
            TodayEntry.Reminder("r1", "Gym", at(6, 45), EntryState.PAST),
            TodayEntry.Event(review, EntryState.UPCOMING),
            TodayEntry.Reminder("r2", "Pick up tile adhesive", at(18, 0), EntryState.UPCOMING),
        ),
        openTodos = 5,
        birthday = UpcomingBirthday("p1", "Mum", LocalDate.of(2026, 12, 13), 9),
        factCount = 42,
        remindersToday = 2,
    )
    AlfredTheme {
        HomeContent(ui, 2, true, {}, {}, {}, {}, {}, {}, {}, {})
    }
}
