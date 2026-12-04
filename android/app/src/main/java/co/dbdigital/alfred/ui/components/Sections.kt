package co.dbdigital.alfred.ui.components

import androidx.compose.foundation.background
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import co.dbdigital.alfred.ui.theme.AlfredTheme

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    action: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val colors = AlfredTheme.colors
    Row(
        modifier = modifier.fillMaxWidth(),
        // Centred, so the action's 44dp touch target doesn't lift its text above the title's line.
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = colors.text)
        if (action != null) {
            Box(
                modifier = Modifier
                    .defaultMinSize(minHeight = 44.dp)
                    .then(if (onAction != null) Modifier.clickable(role = Role.Button, onClick = onAction) else Modifier)
                    .padding(start = 12.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Text(
                    action,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                    color = colors.accent,
                )
            }
        }
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, live: Boolean = false) {
    val colors = AlfredTheme.colors
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        if (live) {
            // 6dp dot with a 4dp soft ring: the ring is a 14dp circle behind it.
            Box(Modifier.size(14.dp).background(colors.accentSoft, CircleShape), contentAlignment = Alignment.Center) {
                Box(Modifier.size(6.dp).background(colors.accent, CircleShape))
            }
            Spacer(Modifier.width(4.dp))
        }
        Text(
            text.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = if (live) colors.accent else colors.textMuted,
        )
    }
}

@Preview(backgroundColor = 0xFF0A0B0A, showBackground = true)
@Composable
private fun SectionsPreview() {
    AlfredTheme {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionHeader("Today", action = "Calendar", onAction = {})
            SectionLabel("Next up", live = true)
            SectionLabel("Coming up")
        }
    }
}
