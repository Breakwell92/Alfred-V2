package co.dbdigital.alfred.assistant.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.dbdigital.alfred.llm.Role
import co.dbdigital.alfred.tools.Draft
import kotlinx.coroutines.flow.StateFlow

private val SwipeDismissDistance = 120.dp
private val SwipeDismissVelocity = 1000.dp // per second

/**
 * Bottom card on a translucent scrim. Rendering is driven only by [ui]: a status line for the
 * state, the draft being confirmed (if any), the transcript, then the live partial while
 * listening. A tap on the card calls [onTapCard] (cut speech short / listen again, or stop a
 * read-back without sending); a tap on the scrim or a downward swipe on the card calls [onDismiss].
 */
@Composable
fun OverlayContent(ui: StateFlow<OverlayUi>, onTapCard: () -> Unit, onDismiss: () -> Unit) {
    val current by ui.collectAsStateWithLifecycle()
    val density = LocalDensity.current
    val dismissConnection = remember(onDismiss, density) {
        SwipeDownToDismiss(
            distancePx = with(density) { SwipeDismissDistance.toPx() },
            velocityPx = with(density) { SwipeDismissVelocity.toPx() },
            onDismiss = onDismiss,
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.4f))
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
                .padding(8.dp)
                .navigationBarsPadding()
                .heightIn(max = 480.dp)
                .nestedScroll(dismissConnection)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onTapCard,
                ),
            shape = RoundedCornerShape(24.dp),
            tonalElevation = 6.dp,
            shadowElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val state = current.state
                stateLine(state)?.let {
                    Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                current.draft?.let { DraftCard(it) }
                current.transcript.forEach { (role, text) -> TranscriptLine(role, text) }
                if (state is OverlayState.Listening && state.partial.isNotBlank()) {
                    TranscriptLine(Role.USER, state.partial)
                }
                if (state is OverlayState.Error) {
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

/** The message awaiting Dan's yes: who it goes to, the subject if any, and the whole body. */
@Composable
private fun DraftCard(draft: Draft) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "${draft.kind} to ${draft.recipient}",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            draft.subject?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Text(
                text = draft.body,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun TranscriptLine(role: Role, text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge,
        fontWeight = if (role == Role.USER) FontWeight.Normal else FontWeight.Medium,
        color = if (role == Role.USER) MaterialTheme.colorScheme.onSurfaceVariant
        else MaterialTheme.colorScheme.onSurface,
    )
}

/**
 * Treats downward drag the card's scroll content leaves unconsumed (i.e. the transcript is at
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

private fun stateLine(state: OverlayState): String? = when (state) {
    OverlayState.Idle -> null
    is OverlayState.Listening -> "Listening…"
    OverlayState.Thinking -> "Thinking…"
    is OverlayState.Speaking -> null
    is OverlayState.Error -> null
    OverlayState.Done -> null
}
