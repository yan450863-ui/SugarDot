package io.github.jackwener.dsh.core.capability

import io.github.jackwener.dsh.core.capability.AppNotes.Kind
import io.github.jackwener.dsh.core.capability.AppNotes.Outcome
import io.github.jackwener.dsh.core.capability.tools.AppNoteTool
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppExperienceTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun args(vararg kv: Pair<String, String>) = JsonObject(kv.associate { it.first to JsonPrimitive(it.second) })
    private fun RouteTracker.launch(pkg: String = "com.shop") = observe("s1", "app_launch", args("package" to pkg), true, "Launched", null, null)
    private fun RouteTracker.tap(label: String?, effective: Boolean = true, vararg a: Pair<String, String> = arrayOf("node" to "e3")) =
        observe("s1", "screen_tap", args(*a), true, if (label != null) "Tapped [$label]\nEffect: page changed." else "Tapped at 10,20",
            if (effective) ActionOutcome.Effective else ActionOutcome.NoEffect, null)

    @Test fun `labelled taps after a launch make a route`() {
        val r = RouteTracker()
        r.newTurn("s1", "帮我看看最近买了什么")
        r.launch()
        r.tap("我的"); r.tap("没反应", effective = false); r.tap("全部订单")
        assertEquals("com.shop" to listOf("我的", "全部订单"), r.route("s1/sub-1"))
        val end = r.finish("s1", ok = true)
        assertTrue(end.success)
        assertEquals("com.shop", end.pkg)
        assertEquals(listOf("我的", "全部订单"), end.route?.second)
        assertNull("the next turn starts without a route", r.route("s1"))
    }

    @Test fun `back pops a step and the route survives`() {
        val r = RouteTracker()
        r.newTurn("s1", "")
        r.launch(); r.tap("我的"); r.tap("收藏")
        r.observe("s1", "screen_key", args("key" to "back"), true, "", ActionOutcome.Effective, null)
        r.tap("设置"); r.tap("返回"); r.tap("全部订单")
        assertEquals(listOf("我的", "全部订单"), r.route("s1")?.second)
    }

    @Test fun `typing, coordinates, long taps and other apps end the route`() {
        fun broken(block: RouteTracker.() -> Unit): Boolean {
            val r = RouteTracker(); r.newTurn("s1", "给张三发消息"); r.launch(); r.tap("我的"); r.block(); r.tap("设置")
            return r.route("s1") == null
        }
        assertTrue(broken { observe("s1", "screen_type", args("text" to "hello"), true, "Typed", ActionOutcome.Effective, null) })
        assertTrue(broken { tap(null, a = arrayOf("x" to "10", "y" to "20")) })
        assertTrue(broken { tap("收藏", a = arrayOf("node" to "e1", "kind" to "long")) })
        assertTrue(broken { observe("s1", "screen_key", args("key" to "enter"), true, "", ActionOutcome.Effective, null) })
        assertTrue(broken { observe("s1", "screen_read", args(), true, "Effect: switched to 微信 (com.tencent.mm).", null, null) })
        assertTrue("named in the request", broken { tap("张三") })
        assertTrue("digits", broken { tap("订单 3") })
        assertTrue("long label", broken { tap("这是一个很长很长的商品标题啊") })
        assertTrue("unlabelled", broken { tap(null) })
        assertFalse(broken { observe("s1", "screen_scroll", args("direction" to "down"), true, "", ActionOutcome.Effective, null) })
        val r = RouteTracker(); r.newTurn("s1", ""); r.launch()
        repeat(RouteTracker.MAX_STEPS + 1) { r.tap("设置") }
        assertNull("too many steps", r.route("s1"))
    }

    @Test fun `only successful turns teach`() {
        val r = RouteTracker()
        r.newTurn("s1", ""); r.launch(); r.tap("我的"); r.tap("全部订单")
        val aborted = r.finish("s1", ok = false)
        assertFalse(aborted.success); assertNull(aborted.route)
        r.newTurn("s1", ""); r.launch(); r.tap("我的"); r.tap("全部订单")
        r.observe("s1", "screen_tap", args("node" to "e1"), false, "x\n\n[Loop guard] Stopped: 3 calls in a row failed. Do not…", null, null)
        val stopped = r.finish("s1", ok = true)
        assertFalse(stopped.success); assertNull(stopped.route)
        r.newTurn("s1", ""); r.launch(); r.tap("我的")
        assertTrue("one step is not a route", r.finish("s1", ok = true).let { it.success && it.route == null })
    }

    @Test fun `new routes never replace approved or stale records even with the same target`() {
        var version = "1 (1)"
        val notes = AppNotes(File(tmp.root, AppNotes.FILE), { if (it == "com.shop") version else null })
        val a = (notes.addRoute("com.shop", listOf("我的", "全部订单")) as AppNotes.Outcome.Saved).note
        assertEquals(Kind.route, a.kind)
        assertEquals("到「全部订单」：我的 → 全部订单", a.text)
        assertEquals("全部订单", AppNotes.routeTarget(a.text))
        assertTrue(notes.isPending(a))
        val original = notes.approve(a.id)!!
        assertEquals(original, (notes.addRoute("com.shop", listOf("我的", "全部订单")) as Outcome.Duplicate).note)
        version = "2 (2)"
        val candidate = (notes.addRoute("com.shop", listOf("个人中心", "全部订单")) as Outcome.Saved).note
        assertTrue(a.id != candidate.id)
        assertEquals(original, notes.get(a.id))
        assertTrue(notes.addRoute("com.shop", listOf("我的", "张三")) is Outcome.Rejected)
        assertTrue(notes.addRoute("com.shop", listOf("我的")) is Outcome.Rejected)
        assertNull(notes.notice(listOf("com.shop"), "商城", query = "全部订单"))
        notes.approve(candidate.id)
        val notice = notes.notice(listOf("com.shop"), "商城", query = "全部订单")!!
        assertTrue(notice.contains("个人中心 → 全部订单"))
        assertFalse(notice.contains("我的 → 全部订单"))
    }

    @Test fun `recall prioritizes the taught goal and caps matching records at three`() {
        val now = longArrayOf(0)
        val notes = AppNotes(File(tmp.root, AppNotes.FILE), { "1 (1)" }, { ++now[0] })
        val steps = listOf("点击「我的」", "点击「收藏」")
        val teaching = (notes.addTeaching("com.a", "查看收藏", steps) as Outcome.Saved).note
        assertTrue(notes.addTeaching("com.a", "查看收藏", steps) is Outcome.Duplicate)
        assertTrue(notes.addTeaching("com.a", "找回历史订单", steps) is Outcome.Saved)
        listOf("收藏在顶部", "收藏夹有搜索框", "收藏需要点星形图标", "按住收藏可排序", "设置在我的页面").forEach { notes.add("com.a", it, Kind.fact) }
        notes.all.value.forEach { notes.approve(it.id) }
        assertNull(notes.notice(listOf("com.a"), "商城"))
        assertNull(notes.notice(listOf("com.b"), "其他应用", query = "查看收藏"))
        val ranked = notes.notice(listOf("com.a"), "商城", max = 100, query = "帮我查看收藏")!!
        assertEquals(3, ranked.lines().count { it.startsWith("{") })
        assertTrue(ranked.lines()[1].contains("点击「收藏」"))
        assertFalse(ranked.contains("设置在我的页面"))
        assertEquals(listOf(teaching.id), AppNotes.rank(notes.all.value, "查看收藏").filter { it.teaching }.map { it.id })
    }

    @Test fun `turn end records the route and asks for reflection only after success`() = runBlocking {
        val notes = AppNotes(File(tmp.root, AppNotes.FILE), { if (it == "com.shop") "1 (1)" else null })
        var on = true
        val x = AppExperience(notes, { on }) { "商城" }
        x.newTurn("s1", "看看订单")
        x.tracker.launch(); x.tracker.tap("我的"); x.tracker.tap("全部订单")
        val reply = x.turnEnded(buildJsonObject { put("sessionId", "s1"); put("ok", true) })
        assertEquals("true", reply["reflect"]?.jsonPrimitive?.content)
        assertEquals("com.shop", reply["package"]?.jsonPrimitive?.content)
        assertEquals("到「全部订单」：我的 → 全部订单", notes.all.value.single().text)
        val reflection = buildJsonObject {
            put("sessionId", "s1"); put("package", "com.shop")
            putJsonArray("notes") {
                addJsonObject { put("text", "退款入口在订单详情页底部"); put("kind", "entry") }
                addJsonObject { put("text", "首页弹窗要点右上角关闭"); put("kind", "route") }
                addJsonObject { put("text", "客服电话 400 123 4567") }
                addJsonObject { put("text", "beyond the cap of three") }
            }
        }
        assertEquals(2, x.reflected(reflection))
        assertEquals(Kind.fact, notes.all.value.last().kind)
        assertTrue(notes.all.value.all(notes::isPending))
        assertNull(notes.notice(listOf("com.shop"), "商城", query = "退款入口"))
        assertEquals(0, x.reflected(reflection))
        on = false
        x.newTurn("s1", "查看设置")
        x.tracker.launch(); x.tracker.tap("我的"); x.tracker.tap("设置")
        assertEquals("false", x.turnEnded(buildJsonObject { put("sessionId", "s1"); put("ok", true) })["reflect"]?.jsonPrimitive?.content)
        on = true
        x.newTurn("s1", "查看设置")
        x.tracker.launch(); x.tracker.tap("我的"); x.tracker.tap("设置")
        assertEquals("false", x.turnEnded(buildJsonObject { put("sessionId", "s1"); put("ok", false) })["reflect"]?.jsonPrimitive?.content)
        assertEquals(3, notes.all.value.size)
    }

    @Test fun `app note only proposes candidates and never exposes or changes a teaching`() = runBlocking {
        val notes = AppNotes(File(tmp.root, AppNotes.FILE), { "1 (1)" })
        val teaching = (notes.addTeaching("com.shop", "查看设置", listOf("点击「我的」", "点击「设置」")) as Outcome.Saved).note
        val approved = notes.approve(teaching.id)!!
        var learning = true
        val experience = AppExperience(notes, { learning }) { it }
        val tool = AppNoteTool(experience) { it }
        val call = CallContext("s1", "test", false)
        experience.newTurn("s1", "设置")
        for (action in listOf("confirm", "approve", "update", "remove", "delete", "setEnabled", "correct", "add")) {
            val result = tool.invoke(args("action" to action, "id" to teaching.id, "app" to "com.shop", "text" to "换掉这个入口"), call)
            assertFalse(result.ok)
        }
        val proposal = args("action" to "add", "app" to "com.shop", "kind" to "entry", "text" to "设置在个人中心的右上角")
        val result = tool.invoke(proposal, call)
        assertTrue(result.ok)
        assertTrue(notes.isPending(notes.all.value.last()))
        assertTrue(tool.invoke(proposal, call).ok)
        learning = false
        assertFalse(tool.invoke(proposal, call).ok)
        assertEquals(2, notes.all.value.size)
        assertEquals(approved, notes.get(teaching.id))
        assertFalse(result.content.filterIsInstance<Content.Text>().any { it.text.contains("右上角") })
    }

    @Test fun `a delayed model reflection cannot restore a deleted note or bypass the learning switch`() = runBlocking {
        val notes = AppNotes(File(tmp.root, AppNotes.FILE), { "1 (1)" })
        var learning = true
        val experience = AppExperience(notes, { learning }) { it }
        val reflection = buildJsonObject {
            put("sessionId", "s1")
            put("package", "com.shop")
            putJsonArray("notes") { addJsonObject { put("text", "搜索框在首页顶部") } }
        }
        suspend fun finish() {
            experience.newTurn("s1", "找到搜索框")
            experience.tracker.launch()
            experience.turnEnded(buildJsonObject { put("sessionId", "s1"); put("ok", true) })
        }
        val existing = (notes.add("com.shop", "搜索框在首页顶部", Kind.entry) as Outcome.Saved).note
        finish()
        notes.remove(existing.id)
        assertEquals(0, experience.reflected(reflection))
        finish()
        learning = false
        assertEquals(0, experience.reflected(reflection))
        assertTrue(notes.all.value.isEmpty())
    }
}
