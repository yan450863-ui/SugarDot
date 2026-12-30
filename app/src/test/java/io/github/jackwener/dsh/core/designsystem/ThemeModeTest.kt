package io.github.jackwener.dsh.core.designsystem

import androidx.compose.ui.graphics.compositeOver
import io.github.jackwener.dsh.core.data.Skin
import io.github.jackwener.dsh.feature.settings.categoryInk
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

    private fun checkPair(ink: Color, surface: Color) {
        val a = ink.luminance()
        val b = surface.luminance()
        val ratio = (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)
        assertTrue("$ink on $surface has contrast $ratio", ratio >= 4.5f)
    }

    @Test fun lightTextAndControlsOnActualSurfaces() {
        for (c in listOf(SugarDsh, SettingsDsh, Skin().palette(SettingsDsh))) with(c) {
            for (surface in listOf(bgBase, bgLayer1, bgLayer3, selector)) {
                for (ink in listOf(labelPrimary, labelSecondary, labelTertiary, labelCaption, actionInk,
                    link, positiveInk, error, success)) checkPair(ink, surface)
            }
            checkPair(onSelectionAccent, selectionAccent)
            checkPair(onSelectionAccent, actionInk)
            checkPair(selectedInk, selectedFill)
            checkPair(actionInk, actionInk.copy(.095f).compositeOver(bgLayer1))
            checkPair(positiveInk, success.copy(.10f).compositeOver(bgLayer1))
        }
        with(SettingsDsh) { assertTrue(bgLayer1.luminance() - bgBase.luminance() >= .1f) }
    }

    @Test fun shortcutsKeepLabelsAndSymbolsLegibleAtBothEnds() = with(SettingsDsh) {
        for ((glyph, tone) in CrystalGlyph.entries.zip(listOf(kindMessages, success, kindTools, amber))) {
            for (end in listOf(false, true)) {
                val face = categoryFace(glyph.accent, end)
                for (ink in listOf(labelPrimary, labelSecondary, categoryInk(tone))) checkPair(ink, face)
            }
        }
    }

    @Test fun userAccentsRemainReadable() {
        for (accent in listOf("#ffffff", "#000000", "#ffff00", "#00ffff", "#425edd")) {
            for (base in listOf(SettingsDsh, NightSugar)) with(Skin(accent = accent).palette(base)) {
                checkPair(labelOnPrimary, brandPrimary)
                checkPair(link, bgLayer1)
                checkPair(link, bgBase)
                if (!isDark) {
                    checkPair(link, selector)
                    assertTrue(borderL2.alpha >= base.borderL2.alpha)
                }
            }
        }
    }

    @Test fun nightTextContrast() {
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
