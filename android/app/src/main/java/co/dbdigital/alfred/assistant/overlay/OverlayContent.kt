package co.dbdigital.alfred.assistant.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.dbdigital.alfred.llm.Role
import kotlinx.coroutines.flow.StateFlow

private val SwipeDismissThreshold = 80.dp

/**
 * Bottom card on a translucent scrim. Rendering is driven only by [ui]; a tap on the scrim
 * or a downward swipe on the card calls [onDismiss].
 */
@Composable
fun OverlayContent(ui: StateFlow<OverlayUi>, onTapCard: () -> Unit, onDismiss: () -> Unit) {
    val current by ui.collectAsStateWithLifecycle()
    val thresholdPx = with(LocalDensity.current) { SwipeDismissThreshold.toPx() }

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
                .pointerInput(onDismiss) {
                    var dragged = 0f
                    detectVerticalDragGestures(
                        onDragStart = { dragged = 0f },
                        onDragEnd = { if (dragged > thresholdPx) onDismiss() },
                        onDragCancel = { dragged = 0f },
                    ) { change, dragAmount ->
                        change.consume()
                        dragged += dragAmount
                    }
                }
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
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                stateLine(current.state)?.let {
                    Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                current.transcript.forEach { (role, text) ->
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (role == Role.USER) FontWeight.Normal else FontWeight.Medium,
                        color = if (role == Role.USER) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

private fun stateLine(state: OverlayState): String? = when (state) {
    OverlayState.Idle -> null
    is OverlayState.Listening -> if (state.partial.isBlank()) "Listening…" else "Listening… ${state.partial}"
    OverlayState.Thinking -> "Thinking…"
    is OverlayState.Speaking -> "Speaking…"
    is OverlayState.Error -> state.message
    OverlayState.Done -> null
}
