package co.dbdigital.alfred.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.dp

private val AlfredShapes = Shapes(
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(22.dp),
)

private fun AlfredColors.toMaterialScheme() = darkColorScheme(
    primary = accent,
    onPrimary = onAccent,
    // Neutral on purpose: stock components must not paint green where the design doesn't allow it.
    primaryContainer = surface2,
    onPrimaryContainer = text,
    secondary = surface2,
    onSecondary = text,
    secondaryContainer = surface2,
    onSecondaryContainer = text,
    tertiary = surface2,
    onTertiary = text,
    tertiaryContainer = surface2,
    onTertiaryContainer = text,
    background = background,
    onBackground = text,
    surface = surface,
    onSurface = text,
    surfaceVariant = surface2,
    onSurfaceVariant = textMuted,
    surfaceContainerLowest = background,
    surfaceContainerLow = surface,
    surfaceContainer = surface,
    surfaceContainerHigh = surface2,
    surfaceContainerHighest = surface2,
    outline = outlineStrong,
    outlineVariant = hairline,
    error = error,
)

/** Alfred's dark theme. There is no light variant. */
@Composable
fun AlfredTheme(content: @Composable () -> Unit) {
    val colors = DarkAlfredColors
    CompositionLocalProvider(LocalAlfredColors provides colors) {
        MaterialTheme(
            colorScheme = colors.toMaterialScheme(),
            typography = AlfredTypography,
            shapes = AlfredShapes,
            content = content,
        )
    }
}

object AlfredTheme {
    val colors: AlfredColors
        @Composable get() = LocalAlfredColors.current
}
