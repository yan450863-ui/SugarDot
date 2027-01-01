package io.github.jackwener.dsh.core.capability

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class SugarDiveTest {
    private class Clock(var ms: Long = 0) {
        val events = ArrayDeque<Long>()
        val wait = DiveWait(DiveSignals(), { ms }, { _, budget ->
            val until = ms + budget
            ms = if (events.isNotEmpty() && events.first() <= until) maxOf(ms, events.removeFirst()) else until
        }, { ms += it })
    }

    private fun button(text: String, y: Int = 10) = UiElement("Button", text, null, null, 5, y, flags = listOf("click"))

    @Test fun imageWaitUsesQuietPeriodAfterSignalsAndKeepsSilentFallback() = runBlocking {
        val signals = DiveSignals()
        var now = 0L
        val wait = DiveWait(signals, { now }, { _, timeout -> now += timeout }, {
            now += it
            if (now <= 180) signals.changed()
        })
        wait.waitForImage(false)
        assertEquals(250L, now)
        wait.waitForImage(false)
        assertEquals(650L, now)
    }

    @Test fun immediateConditionDoesNotWait() = runBlocking {
        val c = Clock()
        assertEquals(1L, c.wait.until(500, 250, { 1L }) { it == 1L })
        assertEquals(0L, c.ms)
    }

    @Test fun irrelevantSignalDoesNotSatisfyCondition() = runBlocking {
        val c = Clock()
        c.events.addAll(listOf(90L, 180L))
        assertEquals(180L, c.wait.until(900, 500, { c.ms }) { it >= 150 })
    }

    @Test fun fallbackAndDeadlineRemainBounded() = runBlocking {
        val c = Clock()
        assertEquals(500L, c.wait.until(900, 500, { c.ms }) { it >= 250 })
        assertEquals(1150L, c.wait.until(650, 500, { c.ms }) { false })
    }

    @Test fun signalsDoNotLoseChangesOrSwallowCancellation() = runBlocking {
        val signal = DiveSignals()
        val before = signal.revision
        signal.changed()
        withTimeout(500) { signal.await(before, 10_000) }
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { signal.await(signal.revision, 10_000) }
        waiting.cancel()
        assertTrue(runCatching { waiting.await() }.exceptionOrNull() is CancellationException)
    }

    @Test fun sameChangedFrameIsAcceptedQuickly() = runBlocking {
        val c = Clock()
        var reads = 0
        assertEquals("loaded", c.wait.settled(false, { reads++; "loaded" }, { it == "loaded" }, { a, b -> a == b }))
        assertEquals(2, reads)
        assertEquals(180L, c.ms)
    }

    @Test fun scrollWaitsForTheMovingList() = runBlocking {
        val c = Clock()
        val y = ArrayDeque(listOf(50, 80, 80))
        assertEquals(80, c.wait.settled(true, { y.removeFirst() }, { it > 0 }, { a, b -> a == b }))
        assertEquals(370L, c.ms)
    }

    @Test fun silentAndEmptyPagesGetFinalCheck() = runBlocking {
        val c = Clock()
        val samples = mutableListOf<Long>()
        val value = c.wait.settled(false, { samples.add(c.ms); c.ms }, { it >= 400 }, { a, b -> a == b })
        assertEquals(400L, value)
        assertEquals(listOf(110L, 400L), samples)
    }

    @Test fun eventStormHasBoundedReadsAndCannotShortenAStaticResult() = runBlocking {
        val c = Clock()
        c.events.addAll((1L..500L).toList())
        var reads = 0
        c.wait.settled(false, { ++reads }, { false }, { _, _ -> false })
        assertEquals(4, reads)
        assertEquals(400L, c.ms)
    }

    @Test fun ownershipLossStopsWaitingWithoutAnotherObservation() = runBlocking {
        val c = Clock()
        var reads = 0
        c.events.add(90L)
        val result = c.wait.until(1000, 500, { if (++reads == 1) "waiting" else null }) {
            it == null || it == "ready"
        }
        assertNull(result)
        assertEquals(2, reads)
        assertEquals(90L, c.ms)
    }

    @Test fun exactMatchWinsAndDistinctButtonsNeverCollapse() {
        val buttons = listOf(button("更多设置"), button("更多"), button("更多"), button("更多"))
        assertEquals(listOf(1, 3), SugarDive.candidates(buttons, "更多") { if (it == 2) 1 else it })
        assertEquals(listOf(0), SugarDive.candidates(buttons, "设置") { it })
        assertTrue(SugarDive.candidates(buttons, "找不到") { it }.isEmpty())
    }

    @Test fun motionUpdatesCoordinatesAndSmallJitterDoesNot() {
        val ids = StableIds()
        val a = ids.assign("app", listOf(button("我的")), 10)
        val b = ids.assign("app", listOf(button("我的", 12)), 10)
        val c = ids.assign("app", listOf(button("我的", 30)), 10)
        assertTrue(SugarDive.samePage(a, b))
        assertTrue(ScreenDiff.of(a, b).empty)
        assertFalse(SugarDive.samePage(a, c))
        assertEquals(listOf(0), ScreenDiff.of(a, c).changed)
    }

    @Test fun sameAppDifferentWindowInvalidatesOldNode() {
        val ids = StableIds()
        val a = ids.assign("app", listOf(button("我的")), 1)
        val b = ids.assign("app", listOf(button("我的")), 2)
        assertFalse(SugarDive.samePage(a, b))
        assertTrue(ScreenDiff.of(a, b).pageChanged)
        assertEquals(StableIds.Lookup.Gone, ids.resolve(a.ids.first(), b))
    }

    @Test fun restrictedSessionsAndDisabledScreenNeverPreview() {
        assertTrue(SugarDive.canPreview(true, false, "session", true, false))
        assertFalse(SugarDive.canPreview(true, true, "session", true, false))
        assertFalse(SugarDive.canPreview(true, false, "session", false, false))
        assertFalse(SugarDive.canPreview(true, false, "session", true, true))
        assertFalse(SugarDive.canPreview(false, false, "session", true, false))
        assertFalse(SugarDive.canPreview(true, false, "", true, false))
    }

    @Test fun previewOmitsInputSystemAndSensitiveData() {
        val f = StableIds().assign("app", listOf(button("下载记录"), button("验证码"), button("输入").copy(editable = true),
            button("状态栏").copy(system = true), button("发送"), button("正文").copy(flags = emptyList()),
            button("禁用").copy(flags = listOf("click","disabled")), button("支付")), 1)
        assertEquals("[e1] 下载记录", SugarDive.preview(f))
    }
}
