package co.dbdigital.alfred.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContrastTest {
    private val c = DarkAlfredColors

    private fun assertPasses(name: String, fg: Color, bg: Color) {
        val ratio = contrastRatio(fg, bg)
        assertTrue("$name contrast $ratio is below 4.5", ratio >= 4.5)
    }

    @Test
    fun whiteOnBlackIs21() {
        assertEquals(21.0, contrastRatio(Color.White, Color.Black), 0.01)
    }

    @Test
    fun textPairsOnBackground() {
        assertPasses("text", c.text, c.background)
        assertPasses("textMuted", c.textMuted, c.background)
        assertPasses("textFaint", c.textFaint, c.background)
        assertPasses("navInactive", c.navInactive, c.background)
        assertPasses("error", c.error, c.background)
    }

    @Test
    fun textPairsOnSurfaces() {
        assertPasses("text/surface", c.text, c.surface)
        assertPasses("textMuted/surface", c.textMuted, c.surface)
        assertPasses("text/surface2", c.text, c.surface2)
        assertPasses("textMuted/surface2", c.textMuted, c.surface2)
    }

    @Test
    fun onAccentOnAccent() {
        assertPasses("onAccent", c.onAccent, c.accent)
    }
}
