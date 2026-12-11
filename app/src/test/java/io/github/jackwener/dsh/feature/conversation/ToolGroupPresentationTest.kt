package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.ToolState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ToolGroupPresentationTest {
    private fun tool(name: String, state: ToolState) = Block.Tool(
        key = name, callId = name, name = name, arguments = "{}", args = null,
        state = state, result = null, error = null, meta = null, startTime = 0, endTime = null,
    )

    @Test fun rejectedWriteIsShownBeforeSuccessfulRead() {
        val labels = ToolPresentation.groupLabels(listOf(
            tool("file_read", ToolState.Done),
            tool("file_write", ToolState.Rejected),
            tool("file_read", ToolState.Done),
        ))
        assertEquals(ToolPresentation.GroupLabel(R.string.tool_write, status = R.string.tool_rejected), labels[0])
        assertEquals(ToolPresentation.GroupLabel(R.string.act_read_done), labels[1])
        assertFalse(labels.any { it.title == R.string.act_write_done })
    }

    @Test fun successfulAndRejectedCallsOfTheSameTypeStayDistinct() {
        val labels = ToolPresentation.groupLabels(listOf(
            tool("screen_tap", ToolState.Done),
            tool("screen_tap", ToolState.Rejected),
            tool("screen_tap", ToolState.Done),
        ))
        assertEquals(ToolPresentation.GroupLabel(R.string.tool_screen_tap, status = R.string.tool_rejected), labels[0])
        assertEquals(ToolPresentation.GroupLabel(R.string.act_tap_done, count = 2), labels[1])
    }

    @Test fun aFailedStoppedOrRunningWriteCannotClaimCompletion() {
        val labels = ToolPresentation.groupLabels(listOf(
            tool("write", ToolState.Error),
            tool("write", ToolState.Stopped),
            tool("write", ToolState.Running),
        ))
        assertEquals(listOf(
            ToolPresentation.GroupLabel(R.string.tool_write, status = R.string.kind_error),
            ToolPresentation.GroupLabel(R.string.tool_write, status = R.string.tool_stopped),
            ToolPresentation.GroupLabel(R.string.act_write_live),
        ), labels)
    }

    @Test fun noCallsYieldNoActionClaims() {
        assertEquals(emptyList<ToolPresentation.GroupLabel>(), ToolPresentation.groupLabels(emptyList()))
    }
}
