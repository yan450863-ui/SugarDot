package io.github.jackwener.dsh.feature.conversation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import io.github.jackwener.dsh.core.session.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class BoardOperationsTest {
    private val a = CanvasElement("a", "shape", x = 40f, y = 20f, width = 80f, height = 40f)
    private val b = a.copy(id = "b", x = 200f, y = 145f)
    private val c = a.copy(id = "c", x = 500f, y = 120f)
    private val edge = CanvasElement("ab", "arrow", from = "a", to = "b", points = listOf(CanvasPoint(155f, 100f)))
    private val scene = listOf(a,b,c,edge)

    @Test fun boardMessagesKeepTheQuestionAndReopenTheSameRegion() {
        val patch = boardPatch("flow", CanvasRegion(2, "图", scene, 0), listOf(a))
        val first = boardMessage(patch, "改颜色\n保留文字", photo = true)
        val second = boardMessage(boardPatch("", null, listOf(a)), "")
        val (body, cards) = splitBoardMessage("看这里\n\n$first\n\n$second")
        assertEquals("看这里", body)
        assertEquals(listOf("flow", ""), cards.map { it.boardId })
        assertEquals("改颜色\n保留文字", cards.first().request)
        assertEquals(first, cards.first().body)
        assertEquals(patch, splitBoardMessage(patch).first)
    }

    @Test fun duplicateMovesBindingsAndPreservesOtherIds() {
        val ids = scene.inFrame(Rect(0f,0f,330f,200f))
        assertEquals(setOf("a", "b"), ids)
        val (copy, selection) = scene.duplicateSelection(ids)!!
        assertEquals(3, selection.size)
        assertEquals(scene, copy.take(scene.size))
        assertTrue(copy.boardValid())
        val newEdge = copy.last()
        assertTrue(newEdge.from in selection && newEdge.to in selection)
        assertEquals(CanvasPoint(179f,124f), newEdge.points.single())
    }

    @Test fun dragIsClampedAsAGroupAndCannotMoveLockedItems() {
        val members = listOf(a.copy(group="x"), b.copy(group="x"), c, edge)
        val next = members.moveSelection(setOf("b"), Offset(-100f,0f), 0f)
        assertEquals(0f, next.first().x)
        assertEquals(160f, next[1].x)
        assertEquals(c, next[2])
        assertEquals(115f, next.last().points.single().x)
        val locked = members.map { if (it.id == "a") it.copy(locked = true) else it }
        assertEquals(locked, locked.moveSelection(setOf("b"), Offset(80f, 0f), 4f))
    }

    @Test fun alignDistributeAndSnapUseActualBounds() {
        val ids = setOf("a", "b", "c")
        val distributed = scene.arrange(ids, BoardAlign.Across)
        assertEquals(270f, distributed[1].x)
        assertTrue(distributed.arrange(ids, BoardAlign.Top).take(3).all { it.y == 20f })
        assertEquals(120f, scene.moveSelection(setOf("b"), Offset(0f,-22f), 4f)[1].y)
        assertEquals(123f, scene.moveSelection(setOf("b"), Offset(0f,-22f), 0f)[1].y)
    }

    @Test fun lockedObjectGetsExplicitUnlockInPatch() {
        val original = CanvasRegion(3, "图", listOf(a.copy(locked = true)), 0)
        val patch = Json.parseToJsonElement(boardPatch("canvas",original,listOf(a))).jsonObject
        assertFalse(patch.getValue("elements").jsonArray.single().jsonObject.getValue("locked").jsonPrimitive.boolean)
        assertFalse(listOf(a,a).boardValid())
        assertFalse(listOf(a,edge).boardValid())
    }
}
