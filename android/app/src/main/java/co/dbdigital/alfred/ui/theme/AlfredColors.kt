package co.dbdigital.alfred.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** Canvas design tokens that Material 3's colour scheme has no slot for. */
data class AlfredColors(
    val background: Color,
    val surface: Color,
    val surface2: Color,
    val navBackground: Color,
    val hairline: Color,
    val outlineStrong: Color,
    val text: Color,
    val textMuted: Color,
    val textFaint: Color,
    val navInactive: Color,
    val accent: Color,
    val onAccent: Color,
    val accentSoft: Color,
    val accentLine: Color,
    val error: Color,
)

private val Accent = Color(0xFF44D62C)

val DarkAlfredColors = AlfredColors(
    background = Color(0xFF0A0B0A),
    surface = Color(0xFF121412),
    surface2 = Color(0xFF1A1D1A),
    navBackground = Color(0xFF0D0F0D),
    hairline = Color(0xFF1E221E),
    outlineStrong = Color(0xFF262A26),
    text = Color(0xFFF2F5F2),
    textMuted = Color(0xFF8E968E),
    textFaint = Color(0xFF747D74),
    navInactive = Color(0xFF7E877E),
    accent = Accent,
    onAccent = Color(0xFF0A0B0A),
    accentSoft = Accent.copy(alpha = 0.12f),
    accentLine = Accent.copy(alpha = 0.36f),
    error = Color(0xFFFF6B5E),
)

val LocalAlfredColors = staticCompositionLocalOf { DarkAlfredColors }
