package co.dbdigital.alfred.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import co.dbdigital.alfred.ui.theme.AlfredTheme

@Composable
fun AlfredListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    faint: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val colors = AlfredTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (faint) colors.textFaint else colors.text,
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (faint) colors.textFaint else colors.textMuted,
                )
            }
        }
        trailing?.invoke()
    }
}

@Preview(backgroundColor = 0xFF0A0B0A, showBackground = true)
@Composable
private fun AlfredListRowPreview() {
    AlfredTheme {
        Column(Modifier.padding(16.dp)) {
            AlfredListRow("Pick up tile adhesive", subtitle = "DIY", onClick = {})
            HorizontalDivider(color = AlfredTheme.colors.hairline)
            AlfredListRow(
                "Alarm - Gym",
                faint = true,
                trailing = { Text("06:45", color = AlfredTheme.colors.textFaint) },
            )
        }
    }
}
