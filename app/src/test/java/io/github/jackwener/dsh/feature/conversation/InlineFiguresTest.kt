package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class InlineFiguresTest {
    private fun block(type: String, value: String) = "```sugardot-visual\n" +
        """{"type":"$type","title":"总量","items":[{"label":"A","value":$value}],"fallback":"不可用"}""" + "\n```"

    @Test fun numbersAreBoundedAndCopied() {
        for (type in listOf("metrics","donut","bars","progress","estimate")) {
            val text = block(type,"12.5")
            assertTrue(replyParts(text).single() is ReplyPart.Data)
            assertTrue(replyTextForCopy(text).contains("12.5"))
            assertEquals(ReplyPart.Loading,replyParts(text.dropLast(3),true).single())
        }
        for ((type, n) in listOf("progress" to "101", "bars" to "-1", "donut" to "0", "metrics" to "1e999", "estimate" to "\"12\"")) {
            assertEquals(ReplyPart.Fallback("不可用"),replyParts(block(type,n)).single())
        }
    }
    @Test fun proseKeepsStructuredMarkdownTogether() {
        assertEquals(listOf("段落","## 标题"),proseBlocks("段落\n\n## 标题"))
        assertEquals(1,proseBlocks("```kt\n\nval a=1\n```").size)
        assertEquals(1,proseBlocks("- one\n\n  two").size)
    }
    @Test fun editsIncludeOriginCoordinatesAndRespectRevision() {
        val box = CanvasElement("box","shape",width=30f,height=30f)
        val region = CanvasRegion(2,"图",listOf(box,box.copy(id="old")),0)
        val patch = Json.parseToJsonElement(boardPatch("a",region,listOf(box.copy(text="新")))).jsonObject
        assertEquals(2,patch["revision"]!!.jsonPrimitive.int)
        assertEquals("old",patch["remove"]!!.jsonArray.single().jsonPrimitive.content)
        val changed = patch["elements"]!!.jsonArray.single().jsonObject
        assertTrue(changed.keys.containsAll(listOf("shape","x","y","text")))
    }
}
