package co.dbdigital.alfred.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import co.dbdigital.alfred.ui.theme.AlfredTheme

private val CardShape = RoundedCornerShape(20.dp)

@Composable
fun AlfredCard(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = AlfredTheme.colors
    val border = BorderStroke(1.dp, if (highlighted) colors.accentLine else colors.hairline)
    val inner: @Composable () -> Unit = {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            content = content,
        )
    }
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier,
            shape = CardShape,
            color = colors.surface,
            border = border,
            content = inner,
        )
    } else {
        Surface(modifier = modifier, shape = CardShape, color = colors.surface, border = border, content = inner)
    }
}

@Preview(backgroundColor = 0xFF0A0B0A, showBackground = true)
@Composable
private fun AlfredCardPreview() {
    AlfredTheme {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AlfredCard(Modifier.fillMaxWidth()) { Text("Plain card", color = AlfredTheme.colors.text) }
            AlfredCard(Modifier.fillMaxWidth(), highlighted = true, onClick = {}) {
                Text("Highlighted card", color = AlfredTheme.colors.text)
            }
        }
    }
}
