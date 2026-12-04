package co.dbdigital.alfred.assistant.overlay

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.dbdigital.alfred.llm.Role
import co.dbdigital.alfred.tools.Draft
import co.dbdigital.alfred.ui.components.AlfredCard
import co.dbdigital.alfred.ui.components.SectionLabel
import co.dbdigital.alfred.ui.theme.AlfredTheme
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

private val SwipeDismissDistance = 120.dp
private val SwipeDismissVelocity = 1000.dp // per second

private val PanelShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
private val ClockFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.UK)

/** Things Alfred can do today, offered before Dan has said anything. */
private val ExamplePhrases = listOf(
    "Wake me at 6:45",
    "Add milk to the shopping list",
    "Text Kate I'm running late",
    "What's on tomorrow?",
)

/**
 * Bottom panel on a translucent scrim, in the canvas look. Rendering is driven only by [ui]: a header with
 * the time and state, earlier turns (scrollable), then the current state — listening (partial and
 * waveform), thinking, speaking, the draft being confirmed, or an error. A tap on the panel or its mic
 * calls [onTapCard] (cut speech short / listen again / retry after an error, or stop a read-back without
 * sending); a tap on the scrim or a downward swipe on the panel calls [onDismiss].
 */
@Composable
fun OverlayContent(ui: StateFlow<OverlayUi>, onTapCard: () -> Unit, onDismiss: () -> Unit) {
    val current by ui.collectAsStateWithLifecycle()
    val colors = AlfredTheme.colors
    val density = LocalDensity.current
    val dismissConnection = remember(onDismiss, density) {
        SwipeDownToDismiss(
            distancePx = with(density) { SwipeDismissDistance.toPx() },
            velocityPx = with(density) { SwipeDismissVelocity.toPx() },
            onDismiss = onDismiss,
        )
    }
    val scroll = rememberScrollState()
    // Keep the current state in view as content arrives; earlier turns stay reachable by scrolling up.
    LaunchedEffect(scroll) { snapshotFlow { scroll.maxValue }.collect { scroll.animateScrollTo(it) } }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .nestedScroll(dismissConnection)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onTapCard,
                ),
            shape = PanelShape,
            color = colors.background,
            border = BorderStroke(1.dp, colors.hairline),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(scroll)
                    .navigationBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Header(current.state)
                PanelBody(current, onTapCard)
            }
        }
    }
}

@Composable
private fun PanelBody(ui: OverlayUi, onMic: () -> Unit) {
    val state = ui.state
    val draft = ui.draft
    if (state is OverlayState.Listening && draft == null) {
        // A new turn: everything said so far is an earlier turn.
        EarlierTurns(ui.transcript)
        Listening(state.partial, ui.level, firstTurn = ui.transcript.none { it.first == Role.USER })
        return
    }
    val split = splitTranscript(ui.transcript)
    if (state == OverlayState.Idle || state == OverlayState.Done) {
        EarlierTurns(ui.transcript)
        return
    }
    EarlierTurns(split.earlier)
    split.question?.let { Quote(it) }
    if (draft != null) {
        // The read-back is the card itself, so Alfred's lines since the question aren't repeated.
        DraftCard(draft)
        SectionLabel("Shall I send that?", live = true)
        return
    }
    when (state) {
        OverlayState.Thinking -> {
            split.since.forEach { AlfredLine(it) }
            ThinkingDots()
        }
        is OverlayState.Speaking -> {
            val before = if (split.since.lastOrNull() == state.text) split.since.dropLast(1) else split.since
            before.forEach { AlfredLine(it) }
            Text(state.text, style = MaterialTheme.typography.titleLarge, color = AlfredTheme.colors.text)
            MicFooter("Tap the mic to interrupt or follow up", "Interrupt or follow up", onMic)
        }
        is OverlayState.Error -> {
            split.since.forEach { AlfredLine(it) }
            ErrorMessage(state.message)
            MicFooter("Tap the mic to try again", "Try again", onMic)
        }
        else -> Unit
    }
}

@Composable
private fun Header(state: OverlayState) {
    val time by produceState(LocalTime.now()) {
        while (true) {
            value = LocalTime.now()
            delay(60_000L - System.currentTimeMillis() % 60_000L)
        }
    }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SectionLabel(stateLabel(state), live = state is OverlayState.Listening)
        Spacer(Modifier.weight(1f))
        Text(time.format(ClockFormat), style = MaterialTheme.typography.bodySmall, color = AlfredTheme.colors.textMuted)
    }
}

private fun stateLabel(state: OverlayState): String = when (state) {
    is OverlayState.Listening -> "Listening"
    OverlayState.Thinking -> "Thinking"
    is OverlayState.Speaking -> "Alfred is speaking"
    is OverlayState.Error -> "Something went wrong"
    OverlayState.Idle, OverlayState.Done -> "Alfred"
}

@Composable
private fun EarlierTurns(turns: List<Pair<Role, String>>) {
    if (turns.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        turns.forEach { (role, text) ->
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge,
                color = if (role == Role.USER) AlfredTheme.colors.textMuted else AlfredTheme.colors.text,
            )
        }
    }
    HorizontalDivider(color = AlfredTheme.colors.hairline)
}

@Composable
private fun Listening(partial: String, level: Float, firstTurn: Boolean) {
    val colors = AlfredTheme.colors
    if (partial.isNotBlank()) {
        Text(partial, style = MaterialTheme.typography.titleLarge, color = colors.text)
    }
    Waveform(level)
    if (firstTurn && partial.isBlank()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Try saying",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
                modifier = Modifier.fillMaxWidth(),
            )
            ExamplePhrases.forEach { ExampleChip(it) }
        }
    }
    Text(
        "Tap to finish, or just stop talking",
        style = MaterialTheme.typography.bodySmall,
        color = colors.textMuted,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ExampleChip(phrase: String) {
    val colors = AlfredTheme.colors
    Text(
        text = "\u201C$phrase\u201D",
        style = MaterialTheme.typography.bodySmall,
        color = colors.text,
        modifier = Modifier
            .background(colors.surface2, CircleShape)
            .border(1.dp, colors.hairline, CircleShape)
            .padding(horizontal = 14.dp, vertical = 9.dp),
    )
}

/** About two dozen accent bars whose heights follow the smoothed mic level, tallest in the middle. */
@Composable
private fun Waveform(level: Float) {
    val accent = AlfredTheme.colors.accent
    val smoothed by animateFloatAsState(level, animationSpec = tween(durationMillis = 140), label = "level")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(WaveformHeight)
            .clearAndSetSemantics { },
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BarProfile.forEachIndexed { i, profile ->
            val height = MinBarHeight + (WaveformHeight - MinBarHeight) * (smoothed * profile)
            Box(
                Modifier
                    .width(4.dp)
                    .height(height)
                    .background(accent.copy(alpha = barAlpha(i)), RoundedCornerShape(2.dp)),
            )
        }
    }
}

private val WaveformHeight = 56.dp
private val MinBarHeight = 4.dp

/** Each bar's share of the full height at full level: an uneven ridge, as in the artboard. */
private val BarProfile = listOf(10, 16, 24, 30, 22, 40, 52, 44, 34, 48, 56, 42, 30, 38, 50, 46, 32, 24, 36, 44, 28, 20, 14, 10)
    .map { it / 56f }

/** Bars fade towards the edges. */
private fun barAlpha(index: Int): Float {
    val centre = (BarProfile.size - 1) / 2f
    return 0.35f + 0.65f * (1f - abs(index - centre) / (centre + 2f))
}

@Composable
private fun Quote(text: String) {
    Text(
        "\u201C$text\u201D",
        style = MaterialTheme.typography.bodyMedium,
        color = AlfredTheme.colors.textMuted,
    )
}

@Composable
private fun AlfredLine(text: String) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = AlfredTheme.colors.text)
}

/** Three accent dots pulsing in turn. */
@Composable
private fun ThinkingDots() {
    val accent = AlfredTheme.colors.accent
    val transition = rememberInfiniteTransition(label = "thinking")
    Row(
        modifier = Modifier
            .padding(vertical = 8.dp)
            .semantics { contentDescription = "Alfred is thinking" },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        repeat(3) { i ->
            val alpha by transition.animateFloat(
                initialValue = 0.25f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 600),
                    repeatMode = RepeatMode.Reverse,
                    initialStartOffset = StartOffset(i * 200),
                ),
                label = "dot$i",
            )
            Box(Modifier.size(10.dp).background(accent.copy(alpha = alpha), CircleShape))
        }
    }
}

/** The message awaiting Dan's yes: who it goes to, the subject if any, and the whole body. */
@Composable
private fun DraftCard(draft: Draft) {
    val colors = AlfredTheme.colors
    AlfredCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "${draft.kind} to ${draft.recipient}",
                style = MaterialTheme.typography.labelLarge,
                color = colors.textMuted,
            )
            draft.subject?.let {
                Text(it, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = colors.text)
            }
            Text(draft.body, style = MaterialTheme.typography.bodyLarge, color = colors.text)
        }
    }
}

@Composable
private fun ErrorMessage(message: String) {
    val colors = AlfredTheme.colors
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
        Icon(
            Icons.Outlined.ErrorOutline,
            contentDescription = null,
            tint = colors.error,
            modifier = Modifier.padding(top = 2.dp).size(18.dp),
        )
        Text(message, style = MaterialTheme.typography.bodyLarge, color = colors.text)
    }
}

/** A hairline, a muted hint and the mic, which does what a tap on the panel does. */
@Composable
private fun MicFooter(hint: String, micDescription: String, onMic: () -> Unit) {
    val colors = AlfredTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        HorizontalDivider(color = colors.hairline)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(hint, style = MaterialTheme.typography.bodySmall, color = colors.textMuted, modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .background(colors.accentSoft, CircleShape)
                    .border(1.dp, colors.accentLine, CircleShape)
                    .clickable(role = SemanticsRole.Button, onClick = onMic)
                    .semantics { contentDescription = micDescription },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Mic, contentDescription = null, tint = colors.accent, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/**
 * Treats downward drag the panel's scroll content leaves unconsumed (i.e. the transcript is at
 * its top, or doesn't scroll) as a pull-to-dismiss. Dismisses when the drag ends past
 * [distancePx], or on a downward fling faster than [velocityPx] after some pull.
 */
private class SwipeDownToDismiss(
    private val distancePx: Float,
    private val velocityPx: Float,
    private val onDismiss: () -> Unit,
) : NestedScrollConnection {
    private var pulled = 0f

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        return if (available.y > 0f) {
            pulled += available.y
            Offset(0f, available.y)
        } else {
            if (consumed.y < 0f || available.y < 0f) pulled = 0f
            Offset.Zero
        }
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        val dismiss = pulled > distancePx || (pulled > 0f && available.y > velocityPx)
        pulled = 0f
        return if (dismiss) {
            onDismiss()
            available
        } else {
            Velocity.Zero
        }
    }
}
