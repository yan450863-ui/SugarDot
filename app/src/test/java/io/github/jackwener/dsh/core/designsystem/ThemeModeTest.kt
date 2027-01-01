package io.github.jackwener.dsh.core.designsystem

import androidx.compose.ui.graphics.compositeOver
import io.github.jackwener.dsh.core.data.Skin
import io.github.jackwener.dsh.feature.settings.categoryInk
import io.github.jackwener.dsh.feature.update.UpdateColors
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

    @Test fun shortcutsKeepLabelsAndSymbolsLegible() = with(SettingsDsh) {
        checkPair(labelPrimary, bgLayer1)
        for (tone in listOf(kindMessages, success, kindTools, amber)) {
            checkPair(categoryInk(tone), bgLayer1)
        }
    }

    @Test fun userAccentsRemainReadable() {
        for (accent in listOf("#ffffff", "#000000", "#ffff00", "#00ffff", "#425edd")) {
            for (base in listOf(SettingsDsh, NightSugar, SugarDsh)) with(Skin(id = "custom", accent = accent).palette(base)) {
                checkPair(labelOnPrimary, brandPrimary)
                checkPair(onSelectionAccent, selectionAccent)
                checkPair(selectedInk, selectedFill)
                if (accent != "#425edd") {
                    assertEquals(brandPrimary, selectionAccent)
                    checkPair(controlThumb, selectionAccent)
                } else assertEquals(Color.White, controlThumb)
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
        val skin = Skin()
        with(skin.palette(NightSugar)) {
            val ink = skin.messageInk(true, skin.userFill(), this)
            assertNotEquals(Color.White, ink)
            checkPair(ink, bubble)
            checkPair(selectionAccent, sidebarActive)
            val selected = actionInk.copy(.14f).compositeOver(floating)
            checkPair(selectionAccent, actionInk.copy(.12f).compositeOver(selected))
            checkPair(labelSecondary, bgLayer3)
            checkPair(selectedInk, selectedFill)
            assertEquals(Color.Black, skin.messageInk(true, Color.White, this))
            assertEquals(Color.White, skin.copy(userInk = "#ffffff").messageInk(true, bubble, this))
        }
        with(UpdateColors(true)) {
            checkPair(buttonInk, primaryFill)
            checkPair(buttonInk, dangerFill)
            checkPair(warn, paper)
        }
    }
}
