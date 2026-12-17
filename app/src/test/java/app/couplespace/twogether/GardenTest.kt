package app.couplespace.twogether

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test

class GardenTest {
    @Test fun bothThemesKeepTextLegible() {
        for (dusk in listOf(0f, 1f)) {
            val colors = gardenColors(dusk)
            with(colors) {
                for (paper in listOf(surface, background, primaryContainer)) {
                    for (text in listOf(onSurface, onSurfaceVariant, primary, error)) {
                        assertContrast(text, paper)
                    }
                }
                assertContrast(onPrimary, primary)
                assertContrast(onError, error)
                assertContrast(onPrimaryContainer, primaryContainer)
                assertContrast(onTertiaryContainer, tertiaryContainer)
            }
        }
    }

    private fun assertContrast(a: Color, b: Color) {
        val light = maxOf(a.luminance(), b.luminance())
        val dark = minOf(a.luminance(), b.luminance())
        val ratio = (light + .05f) / (dark + .05f)
        assertTrue("$a on $b has contrast $ratio", ratio >= 4.5f)
    }

    @Test fun hugReturnsToRestAndDoesNotLoop() {
        assertEquals(0f, gardenHug(-1f), 0f)
        assertEquals(0f, gardenHug(0f), 0f)
        assertEquals(1f, gardenHug(.95f), .001f)
        assertEquals(0f, gardenHug(1.9f), .001f)
        assertEquals(0f, gardenHug(3.8f), 0f)
    }

    @Test fun hugsOnlyPlayForExplicitMessages() {
        assertTrue(isGardenHug(GardenHugMessage))
        assertTrue(isGardenHug("抱抱！"))
        assertFalse(isGardenHug("今天不想抱抱"))
        assertFalse(isGardenHug("你说的抱抱是什么意思？"))
    }

    @Test fun tabsReverseDirectionOnReturn() {
        assertEquals(1, pageDirection(0, 2))
        assertEquals(-1, pageDirection(2, 0))
    }
}
