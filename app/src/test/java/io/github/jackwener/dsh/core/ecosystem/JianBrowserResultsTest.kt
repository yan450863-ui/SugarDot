package io.github.jackwener.dsh.core.ecosystem

import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class JianBrowserResultsTest {
    private fun report(state: String = "moved", beforeY: Double = 0.0, afterY: Double = 600.0, maxY: Double = 1200.0) = Bundle().apply {
        putString("status", "OK"); putString("scrollState", state)
        putDouble("viewportWidth", 360.0); putDouble("viewportHeight", 640.0)
        putDouble("beforeX", 0.0); putDouble("beforeY", beforeY)
        putDouble("afterX", 0.0); putDouble("afterY", afterY)
        putDouble("maxX", 0.0); putDouble("maxY", maxY)
    }

    private fun page() = JSONObject().put("text", "Full page text").put("snapshotId", "same-page")
        .put("elements", JSONArray()).put("targetState", "no_safe_visible_targets")

    @Test fun viewportFailurePreservesReadableTextAndNeverSuggestsRepeatedScroll() {
        val metrics = JianPageMetrics.from(Bundle().apply { putDouble("viewportWidth", 0.0); putDouble("viewportHeight", 0.0) })
        val state = jianSnapshotTargetState("viewport_unavailable", false)
        val result = jianAddSnapshotDiagnostics(page(), state, metrics)
        assertEquals("viewport_unavailable", result.getString("status"))
        assertEquals("Full page text", result.getString("text"))
        assertEquals("same-page", result.getString("snapshotId"))
        assertEquals("page", result.getString("textScope"))
        assertEquals("viewport", result.getString("elementScope"))
        assertEquals(0.0, result.getJSONObject("viewport").getDouble("width"), 0.0)
        assertTrue(result.getString("nextAction").contains("Do not retry scrolling"))
    }

    @Test fun documentLoadingAndNoClickableTargetsAreDifferentStates() {
        val missing = JianPageMetrics.from(Bundle())
        val loading = jianAddSnapshotDiagnostics(page(), "document_not_ready", missing)
        val textOnly = jianAddSnapshotDiagnostics(page(), "no_safe_visible_targets", missing)
        assertEquals("document_not_ready", loading.getString("status"))
        assertEquals("ok", textOnly.getString("status"))
        assertTrue(loading.getString("nextAction").contains("same authorized tab"))
        assertTrue(textOnly.getString("nextAction").contains("form fields"))
        assertFalse(textOnly.has("viewport"))
        assertFalse(textOnly.has("scrollPosition"))
    }

    @Test fun nonzeroTargetsCannotOverrideAnExplicitLayoutFailure() {
        assertEquals("viewport_unavailable", jianSnapshotTargetState("viewport_unavailable", true))
        assertEquals("document_not_ready", jianSnapshotTargetState("document_not_ready", true))
        assertEquals("available", jianSnapshotTargetState(null, true))
        assertTrue(jianLayoutUnavailable("viewport_unavailable"))
        assertFalse(jianLayoutUnavailable("no_safe_visible_targets"))
    }

    @Test fun reportsActualMovementEvenWhenFullPageTextDoesNotChange() {
        val result = JianScrollReport.from(report(), 600).addTo(page(), 600)
        val scroll = result.getJSONObject("scroll")
        assertEquals("Full page text", result.getString("text"))
        assertEquals("moved", scroll.getString("state"))
        assertTrue(scroll.getBoolean("verified"))
        assertTrue(scroll.getBoolean("dispatched"))
        assertEquals(600.0, scroll.getDouble("actualDeltaY"), 0.0)
        assertEquals(1200.0, scroll.getJSONObject("range").getDouble("maxY"), 0.0)
    }

    @Test fun legacyAcknowledgementIsUnverifiedAndHasNoInventedPositions() {
        val result = JianScrollReport.from(Bundle().apply { putString("status", "OK") }, 500).addTo(page(), 500)
        val scroll = result.getJSONObject("scroll")
        assertEquals("unverified", scroll.getString("state"))
        assertFalse(scroll.getBoolean("verified"))
        assertFalse(scroll.has("actualDeltaY"))
        assertFalse(scroll.has("before"))
        assertTrue(result.getString("nextAction").contains("Do not repeat"))
    }

    @Test fun rejectsMovementClaimsWithZeroOppositeOrOutOfRangePosition() {
        for (reply in listOf(report(beforeY = 400.0, afterY = 400.0), report(beforeY = 400.0, afterY = 300.0),
            report(afterY = 2000.0), report().apply { remove("maxY") })) {
            val parsed = JianScrollReport.from(reply, 600)
            assertEquals("unverified", parsed.state)
            assertFalse(parsed.verified)
        }
    }

    @Test fun boundaryReportsStopScrollingOnlyInTheObservedDirection() {
        val bottom = report("at_boundary", 1200.0, 1200.0)
        val result = JianScrollReport.from(bottom, 500).addTo(page(), 500)
        assertEquals("at_boundary", result.getJSONObject("scroll").getString("state"))
        assertTrue(result.getString("nextAction").contains("Do not repeat scrolling"))
        assertEquals("unverified", JianScrollReport.from(bottom, -500).state)
        assertEquals("at_boundary", JianScrollReport.from(report("at_boundary", 0.0, 0.0), -500).state)
        assertEquals("at_boundary", JianScrollReport.from(report("at_boundary", 0.0, 0.0, 0.0), 500).state)
    }

    @Test fun noMovementRemainsAnObservedFailureAndDoesNotSuggestReopening() {
        val result = JianScrollReport.from(report("no_movement", 400.0, 400.0), 500).addTo(page(), 500)
        assertEquals("no_movement", result.getJSONObject("scroll").getString("state"))
        assertTrue(result.getJSONObject("scroll").getBoolean("verified"))
        assertTrue(result.getString("nextAction").contains("Keep the authorized tab"))
        assertEquals("unverified", JianScrollReport.from(report("at_boundary", 400.0, 400.0), 500).state)
    }

    @Test fun layoutFailureCanExplainWhyNoScrollWasDispatched() {
        val state = "viewport_unavailable"
        val result = JianScrollReport(state, false).addTo(page().put("targetState", state), 500, dispatched = false)
        val scroll = result.getJSONObject("scroll")
        assertEquals(state, scroll.getString("state"))
        assertFalse(scroll.getBoolean("verified"))
        assertFalse(scroll.getBoolean("dispatched"))
        assertFalse(scroll.has("actualDeltaY"))
        assertEquals(state, JianScrollReport.from(report().apply { putDouble("viewportHeight", 0.0) }, 500).state)
    }

    @Test fun invalidOrMissingNumbersNeverTurnIntoMeasuredZero() {
        for (value in listOf(Double.NaN, Double.POSITIVE_INFINITY, -1.0)) {
            val reply = report().apply { putDouble("beforeY", value) }
            assertFalse(JianScrollReport.from(reply, 600).verified)
        }
        val reply = report().apply { putString("afterY", "600") }
        assertFalse(JianScrollReport.from(reply, 600).verified)
        val metrics = JianPageMetrics.from(Bundle().apply { putString("scrollY", "0"); putDouble("viewportWidth", Double.NaN) })
        assertNull(metrics.width)
        assertNull(metrics.y)
        assertFalse(metrics.unavailable)
    }

    @Test fun snapshotGeometryDoesNotLoseValidZeroAtTheTopOfAPage() {
        val reply = Bundle().apply {
            putInt("viewportWidth", 360); putDouble("viewportHeight", 640.0)
            putInt("scrollX", 0); putDouble("scrollY", 0.0)
            putDouble("scrollMaxX", 0.0); putDouble("scrollMaxY", 2500.0)
        }
        val result = jianAddSnapshotDiagnostics(page(), "available", JianPageMetrics.from(reply))
        assertEquals(0.0, result.getJSONObject("scrollPosition").getDouble("y"), 0.0)
        assertEquals(360.0, result.getJSONObject("viewport").getDouble("width"), 0.0)
        assertFalse(result.has("nextAction"))
    }

    @Test fun aScrollAcknowledgementCannotHideTheFreshSnapshotLayoutFailure() {
        val result = jianAddSnapshotDiagnostics(page(), "viewport_unavailable", JianPageMetrics.from(Bundle()))
        JianScrollReport.from(report(), 600).addTo(result, 600)
        assertEquals("viewport_unavailable", result.getString("status"))
        assertTrue(result.getString("nextAction").contains("no usable rendering viewport"))
    }
}
