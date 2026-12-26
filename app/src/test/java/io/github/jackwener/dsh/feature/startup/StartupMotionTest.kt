package io.github.jackwener.dsh.feature.startup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupMotionTest {
    @Test fun normalLauncherPlaysOnlyOnce() {
        val gate = StartupLaunchGate()
        assertTrue(gate.shouldPlay(restored = false, normalLauncher = true, animationsEnabled = true))
        assertFalse(gate.shouldPlay(restored = false, normalLauncher = true, animationsEnabled = true))
    }

    @Test fun restoredActivityAndDeepLinksDoNotPlay() {
        assertFalse(StartupLaunchGate().shouldPlay(restored = true, normalLauncher = true, animationsEnabled = true))
        val gate = StartupLaunchGate()
        assertFalse(gate.shouldPlay(restored = false, normalLauncher = false, animationsEnabled = true))
        assertFalse(gate.shouldPlay(restored = false, normalLauncher = true, animationsEnabled = true))
    }

    @Test fun disabledAnimationsAreRespected() {
        assertFalse(StartupLaunchGate().shouldPlay(restored = false, normalLauncher = true, animationsEnabled = false))
    }

    @Test fun formationAndRevealMatchTheApprovedTimeline() {
        val initial = startupFrame(0f)
        assertEquals(0f, initial.mascotAlpha, .001f)
        assertEquals(0f, initial.reveal, .001f)
        val formed = startupFrame(1120f)
        assertEquals(1f, formed.scale, .02f)
        assertEquals(1f, formed.mascotAlpha, .001f)
        assertEquals(0f, formed.particleAlpha, .001f)
        assertEquals(0f, startupFrame(STARTUP_REVEAL_MS).reveal, .001f)
        assertTrue(startupFrame(2100f).reveal in 0.1f..0.9f)
        val end = startupFrame(STARTUP_DURATION_MS + 100f)
        assertEquals(STARTUP_DURATION_MS, end.elapsed, .001f)
        assertEquals(1f, end.reveal, .001f)
        assertEquals(1f, end.handoffAlpha, .001f)
        assertEquals(0f, end.auraAlpha, .001f)
    }

    @Test fun circuitLightMovesThenDisappears() {
        for (delay in listOf(0f, 12f, 42f, 102f)) {
            assertEquals(0f, startupCircuitFrame(1000f, delay).alpha, .001f)
            val early = startupCircuitFrame(1300f, delay)
            val late = startupCircuitFrame(1650f, delay)
            assertTrue(early.progress > 0f)
            assertTrue(late.progress > early.progress)
            assertTrue(late.light > 0f)
            val end = startupCircuitFrame(2500f, delay)
            assertEquals(1f, end.progress, .001f)
            assertEquals(0f, end.alpha, .001f)
            assertEquals(0f, end.light, .001f)
        }
    }
}
