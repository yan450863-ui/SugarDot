package io.github.jackwener.dsh.core.designsystem

import io.github.jackwener.dsh.core.data.ThemeMode
import org.junit.Assert.*
import org.junit.Test
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

class ThemeModeTest {
    @Test fun explicitChoicesOverrideBothSystemModes() {
        for (dark in listOf(false, true)) {
            assertEquals(dark, ThemeMode.System.useDarkPalette(dark))
            assertFalse(ThemeMode.Light.useDarkPalette(dark))
            assertTrue(ThemeMode.Dark.useDarkPalette(dark))
        }
    }

    @Test fun nightTextContrast() {
        fun checkPair(ink: Color, surface: Color) {
            val a = ink.luminance()
            val b = surface.luminance()
            val ratio = (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)
            assertTrue("$ink on $surface has contrast $ratio", ratio >= 4.5f)
        }
        with(NightSugar) {
            for (surface in listOf(bgBase, bgLayer1, bgLayer2, sidebar, floating, inputMajor, codeBlock)) {
                for (ink in listOf(labelPrimary, labelSecondary, labelTertiary, link)) checkPair(ink, surface)
            }
            checkPair(labelPrimary, bubble)
            checkPair(labelPrimary, inlineCode)
            checkPair(labelOnPrimary, brandPrimary)
        }
    }
}
