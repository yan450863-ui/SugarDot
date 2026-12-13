package io.github.jackwener.dsh.feature.conversation

import androidx.compose.ui.geometry.*
import org.junit.Assert.*
import org.junit.Test

class ImageMarkupTest {
    @Test fun regionCoordinatesExcludeLetterboxAndClampToPhoto() {
        val bounds = imageBounds(Size(400f, 900f), 1600, 800)
        assertEquals(Rect(0f, 350f, 400f, 550f), bounds)
        assertEquals(Offset(.5f, .5f), bounds.imagePoint(Offset(200f, 450f)))
        assertEquals(Offset(0f, 1f), bounds.imagePoint(Offset(-100f, 800f)))
    }
    @Test fun reverseDirectionKeepsArrowAndSortsSelection() {
        val mark = ImageMark(ImageTool.Region, Offset(.7f, .8f), Offset(.5f, .1f), 0)
        assertEquals(Rect(.5f, .1f, .7f, .8f), mark.bounds)
        assertEquals(Offset(.7f, .8f), mark.from)
    }
}
