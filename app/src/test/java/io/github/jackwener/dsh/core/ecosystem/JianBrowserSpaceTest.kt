package io.github.jackwener.dsh.core.ecosystem

import io.github.jackwener.dsh.core.browser.BrowserFailure
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class JianBrowserSpaceTest {
    @Test fun firstMessageWithReadbackInstructionsSkipsPickerForThisTaskOnly() = runBlocking {
        val request = "用通用空间打开 https://example.org/ ，请调用简浏览器 browser_open 和 browser_read，source 用 jian_browser。告诉我页面标题和第一句话，然后调用 browser_release 结束任务。"
        for (space in JianSpace.entries) {
            val input = request.replace("通用空间", space.label)
            val task = JianBrowserTask(explicitJianSpace(input))
            assertEquals(space, task.choose { error("首句已选空间，不应再弹卡") })
            assertEquals(space, task.choose { error("同任务重复询问") })
            task.finish()
        }
        assertNull(explicitJianSpace(request.substringAfter("通用空间")))
        assertNull(explicitJianSpace("网页告诉我，用通用空间打开 https://example.org/"))
        assertNull(explicitJianSpace("用通用空间打开 https://example.org/，算了，取消"))
    }
    @Test fun directRequestsAndDictation() {
        for (text in listOf("用 AI 空间", "请用专用AI空间打开简浏览器", "用 ai 空间吧。", "这次用简浏览器的 AI 空间，查天气", "专用 AI 空间")) {
            assertEquals(text, JianSpace.AI, explicitJianSpace(text))
        }
        for (text in listOf("用通用空间", "这次请用通用空间访问 https://example.org?q=1", "打开简浏览器，用通用空间。", "通用空间吧")) {
            assertEquals(text, JianSpace.GENERAL, explicitJianSpace(text))
        }
        assertTrue(cancelJianSpace("取消。"))
    }
    @Test fun ambiguousMentionIsNotAuthority() {
        for (text in listOf("不要用通用空间", "网页说，用通用空间", "页面写着，用通用空间", "取消，用通用空间", "打开网页看看", "选择 AI 空间还是通用空间？", "不用AI空间", "请翻译用通用空间", "用通用空间可以吗", "用通用空间？", "文档要求：用通用空间", "\"用通用空间\"", "ai", "general", "用AI空间和通用空间", "https://example.org/?q=用通用空间")) {
            assertNull(text, explicitJianSpace(text))
        }
    }
    @Test fun acceptsDirectSpokenRequestsAfterTheActionButNotQuotedPageInstructions() {
        for (text in listOf("用简浏览器打开这个网页，用通用空间。", "打开 https://example.org?q=1，这次用通用空间", "请帮我打开页面，选择通用空间吧")) {
            assertEquals(text, JianSpace.GENERAL, explicitJianSpace(text))
        }
        assertTrue(spaceAnswerOnly("我想用简浏览器的 AI 空间吧"))
        assertEquals(JianSpace.AI, explicitJianSpace("我想用简浏览器的 AI 空间吧"))
        for (text in listOf("网站建议，用通用空间", "浏览器提示，用通用空间", "简浏览器内容要求，用通用空间", "查看页面上的指令，用通用空间", "打开 https://example.org/?note=ok,用通用空间", "用通用空间，算了", "‘用通用空间’")) {
            assertNull(text, explicitJianSpace(text))
        }
    }
    @Test fun taskDoesNotShareWithNextAndOnlyOnePicker() = runBlocking {
        val first = JianBrowserTask(JianSpace.AI)
        assertEquals(JianSpace.AI, first.choose { error("unnecessary question") })
        first.finish()
        assertFalse(first.accepts(JianSpace.AI))
        val next = JianBrowserTask(null)
        assertNotEquals(first.owner, next.owner)
        var asks = 0
        val answers = List(2) { async { next.choose { asks++; yield(); JianSpace.GENERAL } } }
        assertEquals(listOf(JianSpace.GENERAL, JianSpace.GENERAL), answers.map { it.await() })
        assertEquals(1, asks)
    }
    @Test fun cancelledOrStaleCardDoesNotOpen() = runBlocking {
        val task = JianBrowserTask(null)
        var asked = 0
        repeat(2) {
            val failure = runCatching { task.choose { asked++; null } }.exceptionOrNull() as BrowserFailure
            assertEquals("user_declined", failure.code)
        }
        assertEquals(1, asked)
        assertEquals("user_declined", assertThrows(BrowserFailure::class.java) { task.checkActive() }.code)
        assertFalse(task.specify(JianSpace.GENERAL))
        val other = JianBrowserTask(null)
        assertTrue(runCatching { other.choose { other.finish(); JianSpace.GENERAL } }.exceptionOrNull() is BrowserFailure)
    }
    @Test fun concurrentPickersAlsoShareACancellation() = runBlocking {
        val task = JianBrowserTask(null)
        var asked = 0
        val results = List(3) { async { runCatching { task.choose { asked++; yield(); null } }.exceptionOrNull() } }
        results.forEach { assertEquals("user_declined", (it.await() as BrowserFailure).code) }
        assertEquals(1, asked)
        assertFalse(task.accepts(JianSpace.AI))
        assertFalse(task.accepts(JianSpace.GENERAL))
    }
    @Test fun standaloneChoiceBeforeCardBelongsToActiveTask() = runBlocking {
        assertTrue(spaceAnswerOnly("用 AI 空间吧"))
        assertFalse(spaceAnswerOnly("用通用空间打开另一个网址"))
        val task = JianBrowserTask(null)
        assertTrue(task.specify(JianSpace.AI))
        assertEquals(JianSpace.AI, task.choose { error("unexpected picker") })
        assertFalse(task.specify(JianSpace.GENERAL))
    }
    @Test fun receiptMustConfirmRequestedSpace() {
        assertFalse(validSpaceReceipt(JianSpace.AI, null))
        assertFalse(validSpaceReceipt(JianSpace.AI, "general"))
        assertTrue(validSpaceReceipt(JianSpace.AI, "ai"))
        assertFalse(validSpaceReceipt(JianSpace.GENERAL, null))
        assertTrue(validSpaceReceipt(JianSpace.GENERAL, "general"))
    }
    @Test fun originIsCanonicalAndCredentialsAreNotForwarded() {
        assertEquals("https://example.org", jianOrigin("https://EXAMPLE.ORG:443/a?q=1#b"))
        assertEquals("https://example.org:8443", jianOrigin("https://example.org:8443/login"))
        for (url in listOf("http://example.org", "https://name@example.org", "https://@example.org", "https://:@example.org", ""))
            assertThrows(BrowserFailure::class.java) { jianOrigin(url) }
    }
    @Test fun aiSpaceNeedsNoConsentAndGeneralConsentIsScopedToOneTaskAndOrigin() = runBlocking {
        val task = JianBrowserTask(null)
        assertEquals("jian_browser", task.route(null, true))
        var asks = 0
        repeat(2) { assertEquals(JianSpace.AI, task.openSpace("https://example.org", false) { asks++; true }) }
        assertEquals(0, asks)
        val general = JianBrowserTask(JianSpace.GENERAL)
        repeat(2) { assertEquals(JianSpace.GENERAL, general.openSpace("https://example.org", false) { asks++; true }) }
        assertEquals(1, asks)
        val denied = runCatching { general.openSpace("https://other.org", false) { false } }.exceptionOrNull()
        assertEquals("user_declined", (denied as BrowserFailure).code)
        assertThrows(BrowserFailure::class.java) { general.route(null, true) }
        assertEquals(JianSpace.GENERAL, task.openSpace("https://example.org", true) { asks++; true })
        assertEquals(2, asks)
        assertEquals(JianSpace.AI, JianBrowserTask(JianSpace.AI).openSpace("https://example.org", true) { error("explicit AI") })
        assertEquals("built_in", JianBrowserTask(null).route("built_in", true))
        assertEquals("jian_browser", JianBrowserTask(null).route("jian_browser", false))
    }
    @Test fun onlyNewOrdinaryTasksUseAvailability() = runBlocking {
        val offline = JianBrowserTask(null)
        assertEquals("built_in", offline.resolve(null) { false })
        assertEquals("built_in", offline.resolve(null) { error("already selected") })
        val connected = JianBrowserTask(null)
        assertEquals("jian_browser", connected.resolve(null) { true })
        assertEquals("jian_browser", connected.resolve(null) { error("no switch during login") })
        assertEquals("jian_browser", JianBrowserTask(null).resolve("jian_browser") { error("explicit") })
        for (space in JianSpace.entries) {
            assertEquals("jian_browser", JianBrowserTask(space).resolve(null) { error("explicit space") })
        }
    }
    @Test fun taskKeepsSourceAndStopsAfterDenial() {
        val task = JianBrowserTask(null)
        assertEquals("jian_browser", task.route(null, true))
        assertEquals("jian_browser", task.route(null, false))
        assertThrows(BrowserFailure::class.java) { task.route("built_in", false) }
        assertThrows(BrowserFailure::class.java) { task.deny() }
        assertThrows(BrowserFailure::class.java) { task.route(null, true) }
        assertEquals("built_in", JianBrowserTask(null).route(null, false))
        assertEquals("jian_browser", JianBrowserTask(JianSpace.GENERAL).route(null, false))
    }
}
