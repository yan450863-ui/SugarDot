package io.github.jackwener.dsh.feature.quick

import android.app.Application
import android.graphics.Rect
import android.graphics.Region
import android.view.accessibility.AccessibilityWindowInfo
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenContextTest {
    private val app = Region(0, 0, 100, 200)
    private val bars = listOf(Rect(0, 0, 100, 10), Rect(0, 190, 100, 200))
    private val system = AccessibilityWindowInfo.TYPE_SYSTEM

    @Test fun disjointSystemBarsDoNotCoverTheContentBetweenThem() {
        val region = Region(bars.first()).apply { union(bars.last()) }
        assertEquals(SourceState.READY, quickWindowState(app, region, system, false, bars))
        region.union(Rect(40, 10, 41, 11))
        assertEquals(SourceState.SYSTEM, quickWindowState(app, region, system, false, bars))
    }

    @Test fun hyperOSGestureHandleWithoutInsetsRequiresTargetedCaptureAndExactBottomEdge() {
        val screen = Region(0, 0, 1220, 2712)
        fun state(rect: Region, limit: Int = 78) = quickWindowState(screen, rect, system, false, emptyList(), limit)
        val handle = Region(0, 2649, 1220, 2712)
        assertEquals(SourceState.READY, state(handle))
        assertEquals(SourceState.SYSTEM, state(handle, 0))
        assertEquals(SourceState.SYSTEM, state(Region(0, 2600, 1220, 2712)))
        assertEquals(SourceState.SYSTEM, state(Region(30, 2649, 1220, 2712)))
        assertEquals(SourceState.SYSTEM, state(Region(0, 2649, 1220, 2710)))
    }

    @Test fun missingInsetsAndExpandedShadeRemainBlocked() {
        assertEquals(SourceState.SYSTEM, quickWindowState(app, Region(bars.first()), system, false, emptyList()))
        assertEquals(SourceState.SYSTEM, quickWindowState(app, Region(app), system, false, bars))
    }

    @Test fun onlyWindowCaptureCanIgnorePassiveLayersOverPartOfTheApp() {
        val strip = Region(10, 130, 95, 200)
        fun state(type: Int, isolated: Boolean = true, focused: Boolean = false, region: Region = strip) =
            quickWindowState(app, region, type, focused, bars, isolatedLayer = isolated)
        for (type in listOf(system, AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, AccessibilityWindowInfo.TYPE_INPUT_METHOD)) {
            assertEquals(SourceState.READY, state(type))
            assertEquals(SourceState.FOCUSED_WINDOW, state(type, focused = true))
        }
        assertEquals(SourceState.SYSTEM, state(system, isolated = false))
        assertEquals(SourceState.KEYBOARD, state(AccessibilityWindowInfo.TYPE_INPUT_METHOD, isolated = false))
        assertEquals(SourceState.APPLICATION, state(AccessibilityWindowInfo.TYPE_APPLICATION))
        assertEquals(SourceState.SYSTEM, state(system, region = Region(app)))
    }

    @Test fun barExceptionRequiresAnUnfocusedSystemWindow() {
        val region = Region(bars.last())
        assertEquals(SourceState.FOCUSED_WINDOW, quickWindowState(app, region, system, true, bars))
        assertEquals(SourceState.KEYBOARD, quickWindowState(app, region, AccessibilityWindowInfo.TYPE_INPUT_METHOD, false, bars))
        assertEquals(SourceState.APPLICATION, quickWindowState(app, region, AccessibilityWindowInfo.TYPE_APPLICATION, false, bars))
        assertEquals(SourceState.ACCESSIBILITY, quickWindowState(app, region, AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, false, bars))
    }

    @Test fun aWindowOutsideTheAppOnlyBlocksWhenFocused() {
        val outside = Region(100, 0, 150, 200)
        assertEquals(SourceState.READY, quickWindowState(app, outside, system, false, bars))
        assertEquals(SourceState.FOCUSED_WINDOW, quickWindowState(app, outside, system, true, bars))
    }
}
