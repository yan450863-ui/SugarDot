package io.github.jackwener.dsh.core.capability

import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** Signals carry no UI data. They may be coalesced, missing or from another window.
 * Only a new observation on the requested display can satisfy the caller. */
internal class DiveSignals {
    private val changes = MutableStateFlow(0L)
    val revision: Long get() = changes.value

    // Accessibility events arrive on the service main thread.
    fun changed() { changes.value++ }

    suspend fun await(previous: Long, timeoutMs: Long) {
        if (timeoutMs > 0) withTimeoutOrNull(timeoutMs) { changes.first { it != previous } }
    }
}

/** Bounded event waits with an independent fallback for devices that suppress events. */
internal class DiveWait(
    private val signals: DiveSignals,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val await: suspend (Long, Long) -> Unit = signals::await,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    suspend fun <T> until(
        timeoutMs: Long, fallbackMs: Long, read: () -> T, matches: (T) -> Boolean,
    ): T {
        val deadline = now() + timeoutMs
        while (true) {
            currentCoroutineContext().ensureActive()
            val revision = signals.revision
            val start = now()
            val value = read()
            val left = deadline - now()
            if (matches(value) || left <= 0) return value
            await(revision, minOf(left, fallbackMs))
            // A continuously updating page must not start an unbounded tree walk loop.
            val resume = minOf(deadline, start + 80)
            (resume - now()).takeIf { it > 0 }?.let { pause(it) }
        }
    }

    // A custom view may never expose a changed tree. Wait for quiet before taking its one fresh image.
    suspend fun waitForImage(scrolling: Boolean) {
        val start = now()
        val deadline = start + if (scrolling) 500L else 400L
        val quiet = if (scrolling) 105L else 70L
        val initial = signals.revision
        pause(if (scrolling) 160L else 110L)
        if (signals.revision == initial) await(initial, deadline - now())
        while (now() < deadline) {
            val before = signals.revision
            pause(minOf(quiet, deadline - now()))
            if (signals.revision == before) return
        }
    }

    /** Never assume a click event, an empty transition or an animated frame means "done".
     * Inspect at most three early samples and one final sample. */
    suspend fun <T> settled(
        scrolling: Boolean, read: () -> T, changed: (T) -> Boolean, stable: (T, T) -> Boolean,
    ): T {
        val start = now()
        val deadline = start + if (scrolling) 500 else 400
        val first = if (scrolling) 160L else 110L
        val quiet = if (scrolling) 105L else 70L
        pause(first)
        var previous: T? = null
        repeat(3) {
            currentCoroutineContext().ensureActive()
            val revision = signals.revision
            val sample = read()
            if (now() >= deadline) return sample
            if (changed(sample)) {
                previous?.let { if (stable(it, sample)) return sample }
                previous = sample
                pause(minOf(quiet, deadline - now()))
            } else {
                previous = null
                val next = now() + quiet
                await(revision, deadline - now())
                (minOf(deadline, next) - now()).takeIf { it > 0 }?.let { pause(it) }
            }
            currentCoroutineContext().ensureActive()
            if (now() >= deadline) return read()
        }
        (deadline - now()).takeIf { it > 0 }?.let { pause(it) }
        currentCoroutineContext().ensureActive()
        return read()
    }
}

internal object SugarDive {
    /** Ignore small layout jitter but never reuse coordinates after a scroll. */
    fun moved(a: UiElement, b: UiElement): Boolean = abs(a.x - b.x) > 8 || abs(a.y - b.y) > 8

    fun samePage(a: Frame, b: Frame): Boolean =
        a.packageName != null && a.packageName == b.packageName && a.windowId == b.windowId &&
            !a.systemUiChanged(b) && sameElements(a.elements, b.elements)

    // A selection may change checked state or draft text without moving any controls.
    fun sameSelectionPage(a: Frame, b: Frame): Boolean =
        a.packageName != null && a.packageName == b.packageName && a.windowId != null && a.windowId == b.windowId &&
            !a.systemUiChanged(b) && sameElements(a.elements, b.elements, selecting = true)

    fun sameElements(a: List<UiElement>, b: List<UiElement>, selecting: Boolean = false): Boolean {
        var j = 0
        for (e in a) {
            if (e.system) continue
            while (j < b.size && b[j].system) j++
            val other = b.getOrNull(j++) ?: return false
            if (e.cls != other.cls || e.resId != other.resId || e.desc != other.desc || e.editable != other.editable ||
                moved(e, other) || (e.text != other.text && !(selecting && e.editable))) return false
            if (e.flags != other.flags) {
                if (!selecting) return false
                val state = setOf("checked", "unchecked", "selected")
                if (e.flags - state != other.flags - state) return false
            }
        }
        while (j < b.size && b[j].system) j++
        return j == b.size
    }

    /** A label on a button and a child describing that same button count as one target. */
    fun <T> candidates(elements: List<UiElement>, query: String, owner: (Int) -> T): List<Int> {
        require(query.isNotBlank())
        val exact = elements.indices.filter { elements[it].let { e -> e.text == query || e.desc == query } }
        return exact.ifEmpty {
            elements.indices.filter { elements[it].label?.contains(query, ignoreCase = true) == true }
        }.distinctBy(owner)
    }

    /** A focused read never taps or reuses coordinates. Keep duplicate rows visible for disambiguation. */
    fun find(frame: Frame, query: String, exact: Boolean): String {
        val matches = frame.elements.indices.filter { i ->
            val e = frame.elements[i]
            !e.system && listOfNotNull(e.text?.takeUnless { e.editable }, e.desc, e.resId).any {
                if (exact) it.equals(query, true) else it.contains(query, true)
            }
        }
        return buildString {
            append("Matches: ${matches.size}. ")
            append(when {
                matches.isEmpty() -> "Check the page or use screen_read. Nothing tapped."
                matches.size > 1 -> "Check the correct row before choosing an id. Nothing tapped."
                else -> "Verify the target before acting. Nothing tapped."
            })
            matches.take(8).forEach { i ->
                val e = frame.elements[i]
                append('\n').append((if (e.editable) e.copy(text = null) else e).line(frame.ids[i]).take(160))
            }
            if (matches.size > 8) append("\nShowing 8. Narrow the query.")
        }
    }

    fun canPreview(viaEngine: Boolean, unattended: Boolean, sessionId: String, enabled: Boolean, locked: Boolean) =
        viaEngine && !unattended && sessionId.isNotBlank() && enabled && !locked

    /** Keep labelled actions and their stable ids. Never return editable values or arbitrary
     * paragraph text as part of a launch. */
    fun preview(frame: Frame): String {
        val actions = mutableListOf<String>()
        for ((i, e) in frame.elements.withIndex()) {
            if (e.system || e.editable || "disabled" in e.flags || "click" !in e.flags) continue
            val label = e.label?.trim()?.takeIf { it.length <= 36 && ScreenDecision.ordinaryText(it) } ?: continue
            if (ScreenDecision.takeover(label) != null) continue
            actions += "[${frame.ids[i]}] $label"
            if (actions.size == 16) break
        }
        return actions.joinToString("\n")
    }
}
