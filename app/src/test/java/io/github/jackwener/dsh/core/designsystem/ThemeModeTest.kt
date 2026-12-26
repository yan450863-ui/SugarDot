package io.github.jackwener.dsh.core.designsystem

import io.github.jackwener.dsh.core.data.ThemeMode
import org.junit.Assert.*
import org.junit.Test

class ThemeModeTest {
    @Test fun explicitChoicesOverrideBothSystemModes() {
        for (dark in listOf(false, true)) {
            assertEquals(dark, ThemeMode.System.useDarkPalette(dark))
            assertFalse(ThemeMode.Light.useDarkPalette(dark))
            assertTrue(ThemeMode.Dark.useDarkPalette(dark))
        }
    }
}
