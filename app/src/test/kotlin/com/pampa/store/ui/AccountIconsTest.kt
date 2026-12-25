package com.pampa.store.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountIconsTest {
    @Test
    fun everyMarkReadsOnItsTile() {
        for (hue in AccountHue.entries) for (fill in listOf(hue.top, hue.bottom)) {
            assertTrue("$hue: ${contrast(hue.ink, fill)}", contrast(hue.ink, fill) >= 3f)
        }
    }

    /** Il significato non può stare nella luce tenue, che non arriva a 3:1. */
    @Test
    fun everyGlyphHasAFullLayerAndDraws() {
        for (glyph in AccountGlyph.entries) {
            assertTrue(glyph.name, glyph.layers.any { it.alpha == 1f })
            assertEquals(glyph.name, glyph.layers.size, glyph.image.root.size)
        }
    }

    @Test
    fun redMeansOnlyDanger() {
        assertEquals(
            setOf(AccountGlyph.Lost, AccountGlyph.Delete),
            AccountGlyph.entries.filter { it.hue == AccountHue.Red }.toSet(),
        )
    }

    private fun contrast(a: Color, b: Color): Float {
        val (light, dark) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (light + 0.05f) / (dark + 0.05f)
    }
}
