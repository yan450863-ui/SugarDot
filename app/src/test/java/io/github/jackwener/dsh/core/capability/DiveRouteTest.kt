package io.github.jackwener.dsh.core.capability

import io.github.jackwener.dsh.core.capability.tools.AppNoteTool
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DiveRouteTest {
    @get:Rule val tmp = TemporaryFolder()
    private val app = "com.shop"
    private val path = listOf("我的", "全部订单")
    private fun store() = AppNotes(File(tmp.root, AppNotes.FILE), { "2" })
    private fun route(notes: AppNotes): AppNotes.Note {
        val added = (notes.addRoute(app, path) as AppNotes.Outcome.Saved).note
        return added
    }
    private fun args(vararg fields: Pair<String, String>) = JsonObject(fields.associate { it.first to JsonPrimitive(it.second) })
    private fun element(text: String, vararg flags: String, x: Int = 20, y: Int = 50) =
        UiElement("TextView", text, null, "label", x, y, flags = flags.toList())
    private fun frame(vararg els: UiElement, pkg: String = app, win: Int = 8) =
        Frame(1, pkg, els.toList(), els.indices.map { "e$it" }, win)
    private fun RouteTracker.read(pkg: String = app, win: Int = 8) =
        observe("s", "screen_read", args(), true, ActionOutcome.ReadChanged, NavigationSample(pkg, 0, win))
    private fun RouteTracker.tap(label: String, verified: Boolean = true, win: Int = 8) =
        observe("s", "screen_tap", args("node" to "e3"), true, ActionOutcome.Effective,
            NavigationSample(app, 0, win, label, verified))

    @Test fun openedAppStartsAtCurrentScreenAndNeedsArrival() {
        val r = RouteTracker()
        r.newTurn("s", "订单")
        r.read(); r.tap("我的", false); r.tap("全部订单")
        assertEquals(app to path, r.finish("s", true).route)
        r.newTurn("s", "订单")
        r.read(); r.tap("我的"); r.tap("全部订单", false)
        assertNull(r.finish("s", true).route)
    }

    @Test fun unknownOutcomeAndSwitchedWindowCannotTeach() {
        val r = RouteTracker()
        r.newTurn("s", "订单")
        r.read(); path.forEach { r.tap(it) }
        r.observe("s", "screen_tap", args(), false, null)
        assertFalse(r.finish("s", true).success)
        r.newTurn("s", "订单")
        r.read(); r.tap("我的"); r.tap("全部订单", win = 17)
        assertNull(r.finish("s", true).route)
        r.newTurn("s", "订单")
        r.read(); r.tap("我的"); r.read("com.other"); r.tap("全部订单")
        assertNull(r.finish("s", true).route)
    }

    @Test fun stoppedRouteNeedsFreshObservationBeforeCorrection() {
        val r = RouteTracker()
        r.newTurn("s", "订单")
        r.read(); r.tap("我的")
        r.observe("s", "screen_tap", args("routeId" to "n1"), false, null, stoppedRoute = true)
        assertNull(r.route("s"))
        r.read(); r.tap("个人中心"); r.tap("全部订单")
        assertEquals(listOf("个人中心", "全部订单"), r.finish("s", true).route?.second)
    }

    @Test fun onlyUniqueReversibleButtonsCanBeUsed() {
        val mine = element("我的")
        assertEquals(0, DiveRoute.target(listOf(mine), "我的"))
        assertNull(DiveRoute.target(listOf(mine, mine), "我的"))
        for (e in listOf(mine.copy(desc = "转账"), mine.copy(system = true), mine.copy(editable = true),
                element("我的", "disabled"), element("我的", "checked"), element("我的", "selected")))
            assertNull(DiveRoute.target(listOf(e), "我的"))
        for (label in listOf("发送", "付款", "下载", "删除", "更多", "收藏", "返回"))
            assertNull(DiveRoute.target(listOf(element(label)), label))
    }

    @Test fun twoStepsVerifyPageAndNeverTrustLayoutMovement() {
        val a = frame(element("我的", "click"))
        val b = frame(element("我的", "selected"), element("全部订单", "click"))
        val c = frame(element("全部订单", "heading"), element("列表"))
        assertTrue(DiveRoute.verified(a, b, "我的", "全部订单"))
        assertTrue(DiveRoute.verified(b, c, "全部订单", null))
        assertFalse(DiveRoute.verified(a, a, "我的", "全部订单"))
        assertFalse(DiveRoute.verified(b, frame(element("全部订单", y = 99)), "全部订单", null))
        assertFalse(DiveRoute.verified(a, frame(element("全部订单"), win = 9), "我的", "全部订单"))
        assertFalse(DiveRoute.verified(a, frame(element("全部订单"), pkg = "com.other"), "我的", "全部订单"))
    }

    @Test fun offeredIdsAreLimitedToThisRequestAndEnabledNote() {
        val n = store()
        val original = route(n)
        val k = AppKnowledge({ emptyList() }, n) { "商城" }
        k.newTurn("s", "看看昨天的订单")
        val token = k.turnToken("s")
        assertNull(k.offeredRoute("s", token, app, original.id))
        assertTrue(k.firstVisitNotice("s", app)!!.contains("routeId"))
        assertEquals(original, k.offeredRoute("s", token, app, original.id))
        assertNull(k.offeredRoute("next", token, app, original.id))
        assertNull(k.offeredRoute("s", token, "com.other", original.id))
        assertTrue(k.claimRoute("s", token, original))
        assertFalse(k.claimRoute("s", token, original))
        n.setEnabled(original.id, false)
        assertNull(k.offeredRoute("s", token, app, original.id))
        n.setEnabled(original.id, true)
        k.newTurn("s", "不要查看全部订单")
        assertNull(k.firstVisitNotice("s", app))
        assertNull(k.offeredRoute("s", token, app, original.id))
    }

    @Test fun modelCorrectionRequiresVerificationAndPreservesIdAcrossRestart() = runBlocking {
        val n = store()
        val original = route(n)
        val x = AppExperience(n, { true }) { "商城" }
        val tool = AppNoteTool(x) { it }
        val call = CallContext("s", "test", false, viaEngine = true)
        val fix = args("action" to "correct", "id" to original.id, "app" to app, "text" to "个人中心 → 全部订单")
        x.newTurn("s", "查看全部订单")
        assertFalse(tool.invoke(fix, call).ok)
        val update = JsonObject(fix + ("action" to JsonPrimitive("update")))
        assertFalse(tool.invoke(update, call).ok)
        x.tracker.read(); x.tracker.tap("个人中心"); x.tracker.tap("全部订单")
        val unseen = JsonObject(fix + ("text" to JsonPrimitive("设置 → 全部订单")))
        assertFalse(tool.invoke(unseen, call).ok)
        assertTrue(tool.invoke(fix, call).ok)
        val reviewed = store()
        val merged = reviewed.all.value.single()
        assertEquals(original.id, merged.id)
        assertTrue(merged.approved && merged.enabled)
        assertTrue(merged.text.contains("个人中心"))
        assertTrue(reviewed.notice(listOf(app), "商城", query = "订单列表")!!.contains("个人中心 → 全部订单"))
        reviewed.setEnabled(original.id, false)
        assertFalse(store().all.value.single().enabled)
    }

    @Test fun learningKeepsManualOptOutAndUsageAcrossRestart() {
        val n = store()
        val old = route(n)
        n.used(old)
        val revision = n.userRevision
        val changed = (n.learnRoute(app, listOf("个人中心", "全部订单"), revision) as AppNotes.Outcome.Saved).note
        assertEquals(old.id, changed.id)
        assertEquals(1, changed.uses)
        assertEquals(revision, n.userRevision)
        n.setEnabled(old.id, false)
        assertTrue(n.learnRoute(app, path, revision) is AppNotes.Outcome.Rejected)
        assertTrue(n.learnRoute(app, path, n.userRevision) is AppNotes.Outcome.Duplicate)
        assertEquals(changed.copy(enabled = false), store().all.value.single())
    }

    @Test fun onlyVerifiedUseCountsAndNoAutomaticDuplicate() {
        val n = store()
        val old = route(n)
        val revision = n.userRevision
        assertNotNull(n.notice(listOf(app), "商城", query = "订单"))
        assertEquals(0, n.get(old.id)!!.uses)
        n.used(old)
        assertEquals(1, n.get(old.id)!!.uses)
        assertEquals(revision, n.userRevision)
        assertTrue(n.learnRoute(app, path, revision) is AppNotes.Outcome.Duplicate)
        assertEquals(1, n.all.value.size)
    }

    @Test fun lateFailureFromAnotherTurnDoesNotPoisonFreshNavigation() {
        val r = RouteTracker()
        r.newTurn("s", "旧请求")
        val older = r.token("s")
        r.newTurn("s", "查看全部订单")
        r.read(); r.tap("我的")
        r.observe("s", "screen_tap", args(), false, null, turn = older)
        r.tap("全部订单")
        assertEquals(path, r.finish("s", true).route?.second)
    }

    @Test fun launchPreviewGivesOneHintAndFullGuideRemainsAvailable() {
        val n = store()
        route(n)
        val k = AppKnowledge({ listOf("shop" to """---
display: 商城
packages: ["com.shop"]
---
## 使用说明
常规入口可查看全部订单""") }, n) { "商城" }
        k.newTurn("s", "查看全部订单")
        assertTrue(k.previewHints("s", app)!!.contains("routeId"))
        val full = k.firstVisitNotice("s", app)!!
        assertTrue(full.contains("常规入口"))
        assertFalse(full.contains("routeId"))
    }

    @Test fun staleSwitchCannotEnableAnEditedEntry() {
        val n = store()
        val old = route(n)
        val shown = (n.learnRoute(app, listOf("个人中心", "全部订单"), n.userRevision) as AppNotes.Outcome.Saved).note
        val edited = (n.correct(shown.id, AppNotes.routeText(listOf("菜单", "全部订单")), "全部订单") as AppNotes.Outcome.Saved).note
        assertNull(n.approve(shown.id, shown))
        assertEquals(edited, n.get(old.id))
        assertEquals(edited.text, n.approve(edited.id, edited)!!.text)
    }

    @Test fun reorderedRowsRetireOldNumbers() {
        val ids = StableIds()
        fun rows(first: String, second: String) = listOf(element(first), element("更多", x = 250),
            element(second, y = 160), element("更多", x = 250, y = 160))
        val old = ids.assign(app, rows("甲", "乙"), 3)
        val changed = ids.assign(app, rows("乙", "甲"), 3)
        assertEquals(StableIds.Lookup.Gone, ids.resolve(old.ids[1], changed))
        assertEquals(StableIds.Lookup.Gone, ids.resolve(old.ids[3], changed))
    }

    @Test fun editorReadbackAndCursorAreExact() {
        assertFalse(TextInput.exactReadback("好好", "好"))
        assertFalse(TextInput.exactReadback("", null))
        assertTrue(TextInput.exactReadback("好好", "好好"))
        assertEquals("ACD" to 1, TextInput.deleteRange("ABCD", 2, 2))
        assertEquals("AD" to 1, TextInput.deleteRange("ABCD", 3, 1))
        assertEquals("AB" to 1, TextInput.deleteRange("A🌿B", 3, 3))
        assertNull(TextInput.deleteRange("A🌿B", 2, 2))
        assertNull(TextInput.deleteRange("a", 0, 0))
    }
}
