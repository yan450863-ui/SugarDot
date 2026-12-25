package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.LoggedEvent
import io.github.jackwener.dsh.core.session.lastVisualFeedback
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyVisualBlocksTest {
    @Test fun scopedImagesNeverDowngradeToSearch() {
        val id="img_"+"a".repeat(32)
        val raw="""{"type":"photo","imageRef":"$id","fallback":"图片"}"""
        val p=resolveVisual(raw) as ReplyPart.Photo
        assertTrue(p.query.isEmpty() && p.imageRef==id)
        assertTrue(resolveVisual(raw.replace(id,"https://example.org")) is ReplyPart.Unrendered)

        assertTrue(groupReplyPhotos(List(7){p}).last().readableText().contains("还有"))
    }
    @Test fun chartOptionsMapCustomColumns() {
        val part = resolveVisual("""{"type":"bars","data":[{"city":"杭州","count":8}],"encoding":{"x":"city","y":"count"},"interactions":{"filter":true,"fullscreen":false},"theme":{"accent":"green"}}""") as ReplyPart.Data
        assertEquals("杭州", part.rows.single().label)
        assertEquals("8", part.rows.single().display)
        assertEquals(ChartOptions("green", false, true), part.options)
    }
    @Test fun galleryGroupingAndCyclicGraph() {
        val p = ReplyPart.Photo("小熊猫", "正面")
        val group = groupReplyPhotos(listOf(p, ReplyPart.Markdown("\n"), p, p)).single() as ReplyPart.PhotoGallery
        assertEquals(3, group.photos.size)
        assertFalse(group.carousel)
        assertTrue((groupReplyPhotos(List(4) { p }).single() as ReplyPart.PhotoGallery).carousel)
        val g = resolveVisual("""{"type":"flowchart","nodes":[{"id":"a","label":"甲"},{"id":"b","label":"乙"}],"edges":[{"from":"a","to":"b"},{"from":"b","to":"a"}]}""") as ReplyPart.Graph
        assertEquals(g.graph.nodes, g.graph.layers().flatten())
    }
    private val payload = """{"type":"steps","items":[{"title":"选文件","text":"在对话里打开。"},{"title":"导出","text":"保存副本到手机。"}]}"""
    private val visual = "```sugardot-visual\n$payload\n```"

    @Test fun completedTemplateKeepsItsPlaceInTheReplyAndCopiesAsText() {
        val reply = "文件先留在对话里。\n\n$visual\n\n原件保留。"
        val parts = replyParts(reply, streaming = true)
        assertEquals(ReplyPart.Markdown("文件先留在对话里。\n\n"), parts.first())
        assertEquals(VisualKind.Steps, (parts[1] as ReplyPart.Visual).kind)
        assertEquals(ReplyPart.Markdown("\n原件保留。"), parts.last())
        val copied = replyTextForCopy(reply)
        assertTrue(copied.contains("2. 导出：保存副本到手机。"))
        assertFalse(copied.contains("sugardot-visual"))
    }

    @Test fun partialTemplateKeepsTheConclusionVisibleAndShowsSafeState() {
        val partial = "先选文件。\n\n```sugardot-visual\n{"
        val conclusion = ReplyPart.Markdown("先选文件。\n\n")
        assertEquals(listOf(conclusion, ReplyPart.Loading), replyParts(partial, streaming = true))
        assertEquals(listOf(conclusion, ReplyPart.Unrendered("{", null, "缺少结束围栏")), replyParts(partial))
    }

    @Test fun photoGalleriesSupportGridCarouselAndCleanAttributionFromCaptions() {
        val gallery = """{"type":"photo_gallery","layout":"carousel","items":[{"query":"red panda face","caption":"正面"},{"query":"red panda side view","caption":"侧面"}],"fallback":"小熊猫不同角度"}"""
        val parsed = resolveVisual(gallery) as ReplyPart.PhotoGallery
        assertTrue(parsed.carousel)
        assertEquals(2, parsed.photos.size)
        assertEquals("正面\n侧面", parsed.readableText().trim())
        assertEquals("电热毯示意图", cleanPhotoCaption("电热毯示意图（来自 Wikimedia Commons）  "))
        assertEquals("商品正面", cleanPhotoCaption("商品正面（来自 360 图片搜索）"))
        val invalid = resolveVisual(gallery.replace("carousel", "stack")) as ReplyPart.Unrendered
        assertTrue(invalid.error.contains("layout"))
        val tooManyGrid = resolveVisual(gallery.replace("carousel", "grid").replace(
            "{\"query\":\"red panda side view\",\"caption\":\"侧面\"}",
            "{\"query\":\"red panda side view\",\"caption\":\"侧面\"},{\"query\":\"red panda back\",\"caption\":\"背面\"},{\"query\":\"red panda tail\",\"caption\":\"尾部\"}",
        )) as ReplyPart.Unrendered
        assertTrue(tooManyGrid.error.contains("最多为 3 张"))
    }

    @Test fun nestedCodeStaysMarkdown() {
        val text = "````markdown\n$visual\n````"
        assertEquals(listOf(ReplyPart.Markdown(text)), replyParts(text))
    }

    @Test fun rendererHintsAreValidatedAndRemainOptional() {
        val valid = resolveVisual("""{"type":"bars","items":[{"label":"甲","value":2}],"encoding":{"x":"label","y":"value"},"interactions":{"fullscreen":true},"theme":{"accent":"blue"},"fallback":"甲为 2。"}""")
        assertTrue(valid is ReplyPart.Data)
        val invalid = resolveVisual("""{"type":"bars","items":[{"label":"甲","value":2}],"interactions":{"fullscreen":"yes"},"fallback":"甲为 2。"}""")
        assertTrue(invalid is ReplyPart.Unrendered)
        assertTrue((invalid as ReplyPart.Unrendered).error.contains("布尔值"))
    }

    @Test fun invalidBlockNeverLeaksMarkupOrHidesFollowingText() {
        val text = "```sugardot-visual\n{invalid}\n```\n后一句。"
        assertEquals(listOf(ReplyPart.Unrendered("{invalid}", null, "需要一个完整的 JSON 对象"), ReplyPart.Markdown("后一句。")), replyParts(text))
        val future = "```sugardot-visual\n{\"version\":2,\"type\":\"svg\",\"fallback\":\"走直连。\"}\n```"
        assertEquals("走直连。", (replyParts(future).single() as ReplyPart.Unrendered).description)
    }

    @Test fun drawingCopiesItsFallbackAndBlocksAreBounded() {
        val svg = "<svg><circle r='4'/></svg>"
        val drawing = "```sugardot-visual\n{\"version\":1,\"type\":\"svg\",\"svg\":\"$svg\",\"fallback\":\"一个圆。\"}\n```"
        assertEquals(listOf(ReplyPart.Drawing(svg, "一个圆。")), replyParts(drawing))
        assertEquals("一个圆。", (replyParts(drawing.substringBeforeLast("\n```")).single() as ReplyPart.Unrendered).description)
        assertEquals("一个圆。", replyTextForCopy(drawing).trim())
        val many = List(7) { drawing }.joinToString("\n")
        assertEquals(3, replyParts(many).filterIsInstance<ReplyPart.Drawing>().size)
        val last = replyParts(many).last() as ReplyPart.Deferred
        assertEquals(7, last.number)
        assertEquals(ReplyPart.Drawing(svg, "一个圆。"), resolveVisual(last.payload))
        assertEquals(7, Regex("一个圆").findAll(replyTextForCopy(many)).count())
    }

    @Test fun oversizedAndBrokenFencesNeverEraseTheSourceOrFollowingProse() {
        val raw = "中文😀".repeat(3000)
        val reply = "```sugardot-visual\n$raw\n```\n最后一段。"
        assertEquals(ReplyPart.Unrendered(raw, null, "图解超过 8192 个字符"), replyParts(reply).first())
        assertTrue(replyTextForCopy(reply).contains(raw))
        assertTrue(replyTextForCopy(reply).endsWith("最后一段。"))
        assertTrue(replyTextForCopy("```sugardot-visual\n未完").contains("未完"))
    }

    @Test fun alignedSeriesKeepTheirValuesAndRejectMissingOrRepeatedGroups() {
        val payload = """{"type":"trends","labels":["周一","周二"],"series":[{"label":"甲","values":[1,3]},{"label":"乙","values":[-1,2.0]}],"fallback":"两组上升"}"""
        val chart = resolveVisual(payload) as ReplyPart.Trends
        assertTrue(chart.readableText().contains("周二\t3\t2.0"))
        for (bad in listOf(payload.replace("-1,", ""), payload.replace("乙", "甲"), payload.replace("-1", "null"))) {
            val failure = resolveVisual(bad) as ReplyPart.Unrendered
            assertEquals(bad, failure.raw)
            assertEquals("两组上升", failure.description)
            assertTrue(failure.error.contains("trends.series"))
        }
    }

    @Test fun relationshipKeepsDirectionAndCopiesOptionalEdgeLabels() {
        val payload = """{"version":1,"type":"relationship","root":"糖点","items":[{"title":"简应用","text":"下载"},{"title":"简浏览器"}],"fallback":"糖点连接两个配套应用。"}"""
        val reply = "```sugardot-visual\n$payload\n```"
        val graph = ReplyPart.Relationship("糖点", listOf(VisualItem("简应用", "下载"), VisualItem("简浏览器", "")))
        assertEquals(listOf(graph), replyParts(reply))
        assertEquals("糖点 → 简应用（下载）\n糖点 → 简浏览器", replyTextForCopy(reply).trim())
        assertEquals("糖点连接两个配套应用。", (replyParts(reply.replace("\"root\"", "\"unknown\"")).single() as ReplyPart.Unrendered).description)
    }

    @Test fun oldRelationshipUsesItsStringTitleAndKeepsTheHeadingWhenCollapsed() {
        val legacy = """{"type":"relationship","title":"SugarDot 引擎结构","root":{"title":"SugarDot 4.0.7"},"items":[{"title":"原生 Node.js"},{"title":"Linux v2"},{"title":"简浏览器"},{"title":"简应用"}]}"""
        val canonical = legacy.replace("{\"title\":\"SugarDot 4.0.7\"}", "\"SugarDot 4.0.7\"")
        assertEquals(resolveVisual(canonical), resolveVisual(legacy))
        assertEquals(4, (resolveVisual(legacy) as ReplyPart.Relationship).targets.size)
        assertEquals("SugarDot 引擎结构", ReplyPart.Deferred(legacy, 7).heading())
        assertEquals(null, visualFeedback(visual.replace(payload, legacy)))
    }

    @Test fun feedbackIncludesDeferredErrorsWithoutEchoingTheReplyOrNestedCode() {
        val bad = """{"type":"relationship","root":"主题","items":[{"title":"分支"},{"text":"private"}]}"""
        val reply = List(6) { visual }.joinToString("\n") + "\n说明\n" + visual.replace(payload, bad)
        val feedback = visualFeedback(reply)!!
        assertTrue(feedback.startsWith("#7 relationship.items[1].title"))
        assertFalse(feedback.contains("private"))
        assertEquals(null, visualFeedback("````markdown\n$reply\n````"))
        assertTrue(visualFeedback(visual.replace(payload, bad.replace("\"主题\"", "42")))!!.contains("relationship.root"))
        val assistant = LoggedEvent(1, "assistant/message", 0, buildJsonObject { putJsonObject("message") { put("content", reply) } })
        val end = LoggedEvent(2, "turn/end", 0, buildJsonObject { putJsonObject("reason") { put("kind", "completed") } })
        assertEquals(feedback, lastVisualFeedback(listOf(assistant, end)))
        assertEquals(null, lastVisualFeedback(listOf(assistant, end, end.copy(type = "turn/start", data = buildJsonObject {}))))
    }

    @Test fun supportsSixStepsWithoutRequiringBoilerplateDescriptions() {
        val rows = (1..6).joinToString(",") { """{"title":"步骤 $it"}""" }
        val reply = "```sugardot-visual\n{\"version\":1,\"type\":\"steps\",\"items\":[$rows]}\n```"
        assertEquals(6, (replyParts(reply).single() as ReplyPart.Visual).items.size)
        assertTrue(replyTextForCopy(reply).trim().endsWith("6. 步骤 6"))
    }

    @Test fun canvasReferenceKeepsItsLocationAndCopiesTheTextEquivalent() {
        val fence = "```sugardot-visual\n{\"version\":1,\"type\":\"canvas\",\"region\":\"board_a\",\"fallback\":\"两条路径。\"}\n```"
        val reply = "先看路径。\n\n$fence\n\n选择直连。"
        assertEquals(ReplyPart.Canvas("board_a", "两条路径。"), replyParts(reply)[1])
        assertTrue(replyTextForCopy(reply).contains("两条路径。"))
        assertFalse(replyTextForCopy(reply).contains("board_a"))
    }
}
