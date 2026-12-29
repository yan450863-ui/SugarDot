package io.github.jackwener.dsh.core.capability

import io.github.jackwener.dsh.core.capability.tools.AppGuideTool
import io.github.jackwener.dsh.core.capability.tools.AppNoteTool
import io.github.jackwener.dsh.core.model.Risk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DiveCommandsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val pkg = "com.shop"
    private val store by lazy { AppNotes(File(tmp.root, AppNotes.FILE), { "2" }) }
    private val k by lazy { AppKnowledge({ emptyList() }, store) { "商城" } }
    private val call = CallContext("s", "c", false, viaEngine = true)
    private val guide by lazy { AppGuideTool(k) { it } }
    private fun args(vararg fields: Pair<String, String>) = JsonObject(fields.associate { it.first to JsonPrimitive(it.second) })
    private fun ToolResult.text() = (content.single() as Content.Text).text
    private fun remember(method: String, goal: String = "查物流"): AppNotes.Note {
        val n = (store.add(pkg, method, AppNotes.Kind.entry, goal = goal) as AppNotes.Outcome.Saved).note
        return store.approve(n.id)!!
    }

    @Test fun oneLineMethodOnlyAppearsForThisAppAndTask() {
        val method = remember("从全部订单进入包裹详情")
        k.newTurn("s", "打开商城，看看昨天的物流")
        val first = k.previewHints("s", pkg)!!
        assertTrue(first.contains(method.text) && first.contains(method.goal))
        assertNull(k.firstVisitNotice("s", pkg))
        assertNull(k.firstVisitNotice("s", "com.other"))
        for (request in listOf("打开商城", "看收藏", "不要查物流", "删除物流")) {
            k.newTurn("s", request)
            assertNull(k.firstVisitNotice("s", pkg))
        }
    }

    @Test fun focusedReadUsesOnlyEnabledReviewedDataAndDoesNotClaimOrReplay() = runBlocking {
        val n = remember("打开全部订单，点包裹信息")
        val path = (store.addRoute(pkg, listOf("我的", "全部订单")) as AppNotes.Outcome.Saved).note
        store.approve(path.id)
        k.newTurn("s", "查看收藏")
        assertEquals(Risk.read, guide.risk)
        suspend fun byId(app: String) = guide.invoke(args("app" to app, "id" to n.id), call).text()
        assertTrue(guide.invoke(args("app" to pkg, "query" to "包裹"), call).text().contains(n.text))
        assertTrue(byId(pkg).contains(n.text))
        assertFalse(byId("com.other").contains(n.text))
        assertFalse(guide.invoke(args("app" to pkg, "id" to n.id, "query" to "物流"), call).ok)
        val route = guide.invoke(args("app" to pkg, "query" to "全部订单"), call).text()
        assertFalse(route.contains("routeId"))
        assertNull(k.offeredRoute("s", k.turnToken("s"), pkg, path.id))
        assertEquals(0, store.get(n.id)!!.uses)
        store.setEnabled(n.id, false)
        assertFalse(byId(pkg).contains(n.text))
        store.requestReview(n.id)
        store.setEnabled(n.id, true)
        assertFalse(byId(pkg).contains(n.text))
    }

    @Test fun methodsRetainNecessaryDetailAndRequireApproval() = runBlocking {
        val ex = AppExperience(store, { true }) { it }
        ex.newTurn("s", "查物流")
        val tool = AppNoteTool(ex) { it }
        suspend fun add(goal: String, body: String) = tool.invoke(args("app" to pkg, "action" to "add",
            "goal" to goal, "text" to body, "kind" to "entry"), call)
        val detail = "查询订单前先按时间范围筛选，找到商品再看对应包裹。" + "必要步骤".repeat(64)
        assertFalse(add("手机号 123456", "打开订单").ok)
        assertTrue(add("查物流", "订单页可直接查包裹" + detail).ok)
        assertNull(k.lookup("s", null, pkg, query = "查物流"))
        val id = store.all.value.single().id
        store.approve(id)
        assertTrue(k.lookup("s", null, pkg, query = "查物流")!!.contains("直接查包裹"))
        assertTrue(k.lookup("s", null, pkg, id = id)!!.contains(detail))
        val changed = store.editOne(pkg, id, "update", "订单详情里选查看物流" + detail, store.userRevision) as AppNotes.Outcome.Saved
        assertTrue(k.lookup("s", null, pkg, id = id)!!.contains("直接查包裹"))
        store.approve(changed.note.id)
        assertTrue(k.lookup("s", null, pkg, id = id)!!.contains("订单详情"))
        assertEquals("查物流", store.get(id)!!.goal)
    }

    @Test fun automaticPreviewKeepsOldMethodsWholeAndFullTextIsAvailableById() {
        val note = remember("在订单页搜商品名。" + "补充说明".repeat(150))
        k.newTurn("s", "查物流")
        val brief = k.firstVisitNotice("s", pkg)!!
        assertTrue(brief.contains("在订单页搜商品名。") && brief.contains("more"))
        assertFalse(brief.contains("补充说明"))
        assertTrue(k.lookup("s", null, pkg, id = note.id)!!.contains(note.text))
    }

    @Test fun longGuidesAreSelectiveAndCanStillBeReadExplicitly() {
        val body = "## 我的\n- 物流在订单详情里\n- 收藏夹在个人中心\n" + "其他内容\n".repeat(60)
        val knowledge = AppKnowledge({ listOf("shop" to "---\ndisplay: 商城\npackages: [\"com.shop\"]\n---\n$body") }, store)
        knowledge.newTurn("s", "帮我查物流")
        val excerpt = knowledge.firstVisitNotice("s", pkg)!!
        assertTrue(excerpt.contains("物流在订单详情里"))
        assertFalse(excerpt.contains("收藏夹"))
        assertNull(knowledge.firstVisitNotice("s", pkg))
        knowledge.newTurn("s", "找收藏夹")
        assertTrue(knowledge.firstVisitNotice("s", pkg)!!.contains("个人中心"))
        assertTrue(knowledge.lookup("s", knowledge.forPackage(pkg), pkg)!!.contains("其他内容"))
    }

    @Test fun lookupsDoNotReplaceOrConsumeAutoHints() {
        val note = remember("详情页看运单")
        remember("先看包裹", "物流")
        remember("用筛选缩小范围", "查看物流")
        k.newTurn("s", "查物流")
        assertTrue(k.lookup("s", null, pkg, id = note.id)!!.contains(note.text))
        val first = k.firstVisitNotice("s", pkg)!!
        assertEquals(2, first.lines().count { it.startsWith("{") })
        assertNull(k.firstVisitNotice("s", pkg))
    }

    @Test fun screenFindReturnsBoundedDuplicateIdsAndHidesEditorValues() {
        val items = List(10) { UiElement("Button", "详情", null, null, 10, it * 50) } +
            UiElement("Edit", "draft", null, "editor", 10, 50, editable = true) +
            UiElement("Button", "status", null, null, 10, 50, system = true)
        val f = StableIds().assign(pkg, items)
        val hits = SugarDive.find(f, "详情", true)
        assertTrue(hits.contains("Matches: 10") && hits.contains("[e1]") && hits.contains("[e8]"))
        assertFalse(hits.contains("[e9]"))
        assertTrue(SugarDive.find(f, "详", true).contains("Matches: 0"))
        assertFalse(SugarDive.find(f, "editor", false).contains("draft"))
        assertTrue(SugarDive.find(f, "draft", false).contains("Matches: 0"))
        assertTrue(SugarDive.find(f, "status", false).contains("Matches: 0"))
    }

    @Test fun unrelatedGuidesAndPartialPackageNamesDoNotMatch() = runBlocking {
        val notes = remember("从全部订单看物流")
        val knowledge = AppKnowledge({ listOf("shop" to "---\ndisplay: 商城\npackages: [\"com.shop\"]\n---\n## 资料\n收藏在底部") }, store)
        val tool = AppGuideTool(knowledge) { it }
        knowledge.newTurn("s", "查天气")
        assertNull(knowledge.firstVisitNotice("s", pkg))
        val partial = tool.invoke(args("app" to "com.sho", "query" to "查物流"), call)
        assertFalse(partial.text().contains(notes.text))
        assertFalse(tool.invoke(args("app" to "商城", "id" to notes.id), call).ok)
        val reply = tool.invoke(args("app" to pkg, "query" to "收藏"), call).text()
        assertTrue(reply.contains("收藏在底部"))
        assertFalse(reply.contains(notes.text))
    }

    @Test fun optionalHintFailuresAreIsolatedAndCancellationSurvives() {
        assertNull(optionalDiveHint<String> { error("optional") })
        assertThrows(CancellationException::class.java) { optionalDiveHint<Unit> { throw CancellationException() } }
    }
}
