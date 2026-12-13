package io.github.jackwener.dsh.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TeachingSessionTest {
    private val target = "com.example.viewer"
    private val session = TeachingSession()

    private fun begin() {
        assertNull(session.start(target, consent = true, now = 0))
        session.windowChanged(1, 1, target, now = 100)
    }

    @Test fun requiresConsentAndOneForegroundTargetBeforeReadingClicks() {
        assertNotNull(session.start(target, consent = false, now = 0))
        assertNotNull(session.start("", consent = true, now = 0))
        session.click(target, 1, 1) { error("idle") }
        assertNull(session.start(target, consent = true, now = 2))
        assertNotNull(session.start("other.app", consent = true, now = 3))
        session.windowChanged(5, 5, "other.app", 4)
        session.windowChanged(1, 5, target, 4)
        session.click(target, 5, 5) { error("waiting") }
        assertEquals(TeachingPhase.Waiting, session.state.phase)
        session.windowChanged(1, 1, target, 6)
        session.click(target, 4, 7) { error("before entry") }
        session.click("other.app", 8, 8) { error("another app") }
        session.click(null, 9, 9) { error("unknown source") }
        assertEquals(TeachingPhase.Recording, session.state.phase)
        assertEquals(target, session.state.packageName)
        assertEquals(0, session.state.stepCount)
        assertEquals(0, session.state.missedCount)
    }

    @Test fun acceptsOnlyExactUnambiguousNavigationEntries() {
        assertEquals("点击「设置」", TeachingSteps.click("设置", null))
        assertEquals("点击「相册」", TeachingSteps.click(null, "相册"))
        assertEquals("点击「我的」", TeachingSteps.click(StringBuilder("我的"), "我的"))
        assertTrue(TeachingSteps.isSafe("点击「全部订单」"))
        for (label in listOf("排行榜", "销量", "销量榜", "发票管理", "开票记录")) {
            assertEquals("点击「$label」", TeachingSteps.click(label, null))
            assertEquals("点击「$label」", TeachingSteps.click(null, label))
            assertTrue(TeachingSteps.isSafe("点击「$label」"))
        }
        assertNull(TeachingSteps.click("销量", "排行榜"))
        assertNull(TeachingSteps.click("设置", "确认付款"))
        assertNull(TeachingSteps.click("张三", "设置"))
        assertNull(TeachingSteps.click(null, null))
        for (label in listOf("", " 设置", "设置\n", "我的１", "订单 2", "验证码", "姓名", "张三", "你好", "123456",
            "销量 12", "发票管理张三", "发票号码", "申请开票", "排行榜\n", "账号", "登录", "密码", "输入", "¥12",
            "提交", "发送", "确认", "支付", "付款", "转账", "删除", "复制", "截图", "授权")) {
            assertNull(label, TeachingSteps.click(label, null))
            assertNull(label, TeachingSteps.click(null, label))
            assertFalse(label, TeachingSteps.isSafe("点击「$label」"))
        }
        assertFalse(TeachingSteps.isSafe("向下滚动"))
        assertFalse(TeachingSteps.isSafe("点击「我的」\n点击「设置」"))
    }

    @Test fun missedClicksKeepOnlyGapPositionsAndRequireExplicitReview() {
        begin()
        session.click(target, 101, 102) { null }
        session.click(target, 101, 103) { error("duplicate miss") }
        session.click(target, 104, 105) { "点击「排行榜」" }
        session.click(target, 106, 107) { "点击「张三」" }
        session.click(target, 108, 109) { TeachingSteps.click("销量", "未知内容") }
        session.click(target, 110, 111) { "点击「销量」" }
        session.click(target, 112, 113) { null }
        assertEquals(4, session.state.missedCount)
        assertEquals(2, session.state.stepCount)
        assertTrue(session.state.steps.isEmpty())
        assertFalse(session.state.toString().contains("张三"))
        session.stop()
        val review = session.state
        assertEquals(mapOf(0 to 1, 1 to 2, 2 to 1), review.missedAfter)
        assertTrue(review.message.contains("4 次点击未识别"))
        assertEquals(listOf("点击「排行榜」", "点击「销量」"), review.steps)
        assertFalse(review.toString().contains("张三"))
        assertNull(review.selectedSteps(emptySet()))
        assertNull(review.selectedSteps(setOf(0, 1), acceptMissing = true))
        assertEquals(listOf("点击「销量」"), review.selectedSteps(setOf(0), acceptMissing = true))
    }

    @Test fun unknownOnlyLessonExplainsWhyNothingCanBeSavedAndResets() {
        begin()
        session.click(target, 101, 101) { null }
        session.click(target, 102, 102) { "点击「未知内容」" }
        session.stop()
        assertEquals(TeachingPhase.Idle, session.state.phase)
        assertTrue(session.state.message.contains("2 次点击均未识别"))
        assertFalse(session.state.toString().contains("未知内容"))
        assertNull(session.state.selectedSteps(emptySet(), acceptMissing = true))
        begin()
        session.click(target, 101, 101) { null }
        session.cancel()
        assertEquals(TeachingState(), session.state)
        begin()
        session.click(target, 101, 101) { "点击「发票管理」" }
        session.stop()
        assertEquals(0, session.state.missedCount)
        assertEquals(listOf("点击「发票管理」"), session.state.selectedSteps(emptySet()))
    }

    @Test fun pauseAndControlClicksDoNotRecordOrEndTheLesson() {
        begin()
        session.click(target, 101, 110) { "点击「我的」" }
        session.click(target, 101, 112) { error("duplicate") }
        session.click("io.github.jackwener.dsh", 113, 114) { error("overlay") }
        session.pause()
        session.click(target, 120, 121) { error("paused") }
        assertEquals(TeachingPhase.Paused, session.state.phase)
        assertEquals(1, session.state.stepCount)
        assertTrue(session.state.steps.isEmpty())
        session.resume(true, 200)
        session.click(target, 199, 203) { error("delayed click from pause") }
        session.click(target, 210, 211) { "点击「提交」" }
        session.click(target, 212, 213) { "点击「设置」" }
        assertEquals(2, session.state.stepCount)
        assertTrue(session.state.steps.isEmpty())
        session.stop()
        assertEquals(listOf("点击「我的」", "点击「设置」"), session.state.steps)
        assertEquals(mapOf(1 to 1), session.state.missedAfter)
    }

    @Test fun leavingTheAppStopsEvenWhenPausedAndCannotResumeAfterReturn() {
        begin()
        session.click(target, 102, 104) { "点击「收藏」" }
        session.pause()
        session.windowChanged(2, 2, "other.app", 150)
        session.windowChanged(1, 1, target, 200)
        session.resume(true, 201)
        session.click(target, 202, 203) { error("review") }
        assertEquals(TeachingPhase.Review, session.state.phase)
        assertFalse(session.state.active)
        assertEquals(listOf("点击「收藏」"), session.state.steps)
        assertNotNull(session.start(target, consent = true, now = 205))
        session.cancel()
        assertEquals(TeachingState(), session.state)
    }

    @Test fun waitingAndPausedTimeCountAgainstTheDeadline() {
        session.start(target, true, 0)
        session.windowChanged(1, 1, target, 20_000)
        assertEquals(TeachingPhase.Idle, session.state.phase)
        begin()
        session.click(target, 101, 101) { null }
        session.click(target, 102, 103) { "点击「我的」" }
        session.pause()
        session.resume(true, 90_000)
        assertEquals(TeachingPhase.Idle, session.state.phase)
        assertTrue(session.state.packageName.isEmpty())
        assertTrue(session.state.steps.isEmpty())
        assertEquals(0, session.state.missedCount)
        begin()
        session.click(target, 89_999, 90_000) { error("expired") }
        assertFalse(session.state.active)
    }

    @Test fun cancelClearsPrivateStepsAndTheTwelfthClickEndsCapture() {
        begin()
        session.click(target, 102, 103) { "点击「首页」" }
        session.cancel()
        begin()
        session.stop()
        assertEquals(TeachingPhase.Idle, session.state.phase)
        begin()
        session.click(target, 101, 101) { null }
        repeat(12) { index -> session.click(target, 102L + index, 120) { "点击「设置」" } }
        session.click(target, 121, 122) { error("limit") }
        assertEquals(TeachingPhase.Review, session.state.phase)
        assertEquals(12, session.state.stepCount)
        assertEquals(mapOf(0 to 1), session.state.missedAfter)
        assertNull(session.state.selectedSteps(emptySet()))
        assertEquals(List(12) { "点击「设置」" }, session.state.steps)
    }

    @Test fun controlBarAndSameAppWindowsPreserveTheLessonButLosingFocusBlocksClicks() {
        begin()
        session.windowChanged(10, 1, "io.github.jackwener.dsh", 101)
        session.windowChanged(10, 1, null, 102)
        assertTrue(session.inTarget(1))
        assertFalse(session.inTarget(10))
        session.pause()
        session.windowChanged(10, 1, "io.github.jackwener.dsh", 110)
        session.resume(session.inTarget(1), 120)
        session.windowChanged(2, 2, null, 130)
        assertFalse(session.inTarget(1))
        assertFalse(session.inTarget(2))
        session.click(target, 131, 132) { error("unverified window") }
        session.windowChanged(2, 2, target, 135)
        assertTrue(session.inTarget(2))
        session.click(target, 140, 142) { "点击「目录」" }
        session.checkFocus(null, 200)
        assertFalse(session.inTarget(2))
        session.checkFocus(null, 700)
        assertEquals(TeachingPhase.Review, session.state.phase)
        assertEquals(listOf("点击「目录」"), session.state.steps)
        assertFalse(session.inTarget(2))
    }
}
