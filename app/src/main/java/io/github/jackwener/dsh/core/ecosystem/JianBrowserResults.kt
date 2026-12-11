package io.github.jackwener.dsh.core.ecosystem

import android.os.Bundle
import org.json.JSONObject
import kotlin.math.abs

/** Optional observations from the browser, in CSS pixels. Missing fields never become zero. */
internal data class JianPageMetrics(
    val width: Double?, val height: Double?,
    val x: Double?, val y: Double?, val maxX: Double?, val maxY: Double?,
) {
    val unavailable get() = width == 0.0 || height == 0.0

    fun addTo(page: JSONObject) {
        if (width != null && height != null) page.put("viewport", JSONObject().put("width", width).put("height", height))
        if (x != null && y != null && maxX != null && maxY != null) {
            page.put("scrollPosition", JSONObject().put("x", x).put("y", y).put("maxX", maxX).put("maxY", maxY))
        }
    }

    companion object {
        fun from(reply: Bundle) = JianPageMetrics(reply.observed("viewportWidth"), reply.observed("viewportHeight"),
            reply.observed("scrollX"), reply.observed("scrollY"), reply.observed("scrollMaxX"), reply.observed("scrollMaxY"))
    }
}

internal fun jianAddSnapshotDiagnostics(page: JSONObject, targetState: String, metrics: JianPageMetrics): JSONObject = page.apply {
    put("textScope", "page")
    put("elementScope", "viewport")
    put("targetState", targetState)
    put("status", if (jianLayoutUnavailable(targetState)) targetState else "ok")
    metrics.addTo(this)
    jianSnapshotNextAction(targetState)?.let { put("nextAction", it) }
}

internal data class JianScrollReport(
    val state: String, val verified: Boolean,
    val beforeX: Double? = null, val beforeY: Double? = null,
    val afterX: Double? = null, val afterY: Double? = null,
    val maxX: Double? = null, val maxY: Double? = null,
) {
    fun addTo(page: JSONObject, delta: Int, dispatched: Boolean = true): JSONObject = page.apply {
        put("scroll", JSONObject().put("state", state).put("verified", verified)
            .put("dispatched", dispatched).put("requestedDeltaY", delta).apply {
                if (beforeX != null && beforeY != null) put("before", JSONObject().put("x", beforeX).put("y", beforeY))
                if (afterX != null && afterY != null) put("after", JSONObject().put("x", afterX).put("y", afterY))
                if (maxX != null && maxY != null) put("range", JSONObject().put("maxX", maxX).put("maxY", maxY))
                if (beforeY != null && afterY != null) put("actualDeltaY", afterY - beforeY)
            })
        if (jianLayoutUnavailable(optString("targetState"))) return@apply
        when (state) {
            "viewport_unavailable", "document_not_ready" -> jianSnapshotNextAction(state)?.let { put("nextAction", it) }
            "at_boundary" -> put("nextAction", "The page is at the requested scroll boundary. Do not repeat scrolling in this direction; use the current snapshot or choose another action.")
            "no_movement" -> put("nextAction", "The browser observed no scroll movement. Keep the authorized tab; do not repeat the same scroll expecting different full-page text.")
            "unverified" -> put("nextAction", "The browser acknowledged the command without a valid movement report. Movement is unverified; unchanged full-page text does not prove success or failure. Do not repeat the scroll blindly. Update Jian Browser if movement reports are needed.")
        }
    }

    companion object {
        fun from(reply: Bundle, delta: Int): JianScrollReport {
            val raw = reply.getString("scrollState")
            val width = reply.observed("viewportWidth")
            val height = reply.observed("viewportHeight")
            if (raw in setOf("viewport_unavailable", "document_not_ready")) return JianScrollReport(raw!!, false)
            if (width == 0.0 || height == 0.0) return JianScrollReport("viewport_unavailable", false)
            val bx = reply.observed("beforeX")
            val by = reply.observed("beforeY")
            val ax = reply.observed("afterX")
            val ay = reply.observed("afterY")
            val mx = reply.observed("maxX")
            val my = reply.observed("maxY")
            if (width == null || height == null || bx == null || by == null || ax == null || ay == null || mx == null || my == null ||
                ax > mx + 1 || ay > my + 1 || delta == 0) return JianScrollReport("unverified", false)
            val moved = abs(ay - by) > 0.5
            val boundary = if (delta > 0) ay >= my - 0.5 else ay <= 0.5
            val valid = when (raw) {
                "moved" -> moved && (ay - by) * delta > 0
                "at_boundary" -> !moved && boundary
                "no_movement" -> !moved
                else -> false
            }
            return JianScrollReport(if (valid) raw!! else "unverified", valid, bx, by, ax, ay, mx, my)
        }
    }
}

@Suppress("DEPRECATION")
private fun Bundle.observed(key: String): Double? = (get(key) as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 }
