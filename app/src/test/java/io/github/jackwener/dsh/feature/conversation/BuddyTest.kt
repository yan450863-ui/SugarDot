package io.github.jackwener.dsh.feature.conversation

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BuddyTest {
    private val bounds = BuddyBounds(300, 500, 56)

    @Test fun stylesRoundTrip() {
        val encoded = mutableSetOf<String>()
        for (role in BuddyRole.entries) for (hat in BuddyHat.entries) for (face in BuddyFace.entries) {
            val style = BuddyStyle(role, hat, face)
            encoded.add(style.encode())
            assertEquals(style, BuddyStyle.decode(style.encode()))
        }
        assertEquals(240, encoded.size)
        assertNull(BuddyStyle.decode("v1/Violet/Unknown/Glasses"))
        assertNull(BuddyStyle.decode("v2/Violet/None/Glasses"))
    }

    @Test fun favoriteAndSavedStylesStayDistinct() {
        val ids = List(8) { "task-$it" }
        val favorite = BuddyStyle(BuddyRole.Mint, BuddyHat.Sprout, BuddyFace.Blush)
        val assigned = assignBuddies(ids, favorite) { null }
        assertEquals(favorite, assigned[ids.first()])
        assertEquals(8, assigned.values.map { it.role }.distinct().size)
        assertEquals(assigned, assignBuddies(ids.reversed(), null, assigned::get))
    }

    @Test fun releaseSnapsToClosestEdge() {
        assertEquals(BuddyEdge.Left, bounds.nearest(IntOffset(5, 90)).edge)
        assertEquals(BuddyEdge.Right, bounds.nearest(IntOffset(288, 430)).edge)
        assertEquals(BuddyEdge.Top, bounds.nearest(IntOffset(95, -20)).edge)
        assertEquals(BuddyEdge.Bottom, bounds.nearest(IntOffset(95, 490)).edge)
    }

    @Test fun neighborsAndCardDoNotOverlap() {
        val anchor = IntOffset(0, 250)
        val neighbor = bounds.available(bounds.nearest(anchor), listOf(anchor))!!
        assertEquals(IntOffset(0, 194), neighbor)
        val card = bounds.cardPosition(anchor, IntSize(248, 124), 48, listOf(anchor, neighbor))
        assertEquals(IntOffset(56, 212), card)
    }
}
