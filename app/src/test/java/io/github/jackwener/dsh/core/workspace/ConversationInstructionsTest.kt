package io.github.jackwener.dsh.core.workspace

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ConversationInstructionsTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test fun instructionsSurviveReloadAndCanBeClearedIndependently() = runBlocking {
        val directory = File(temporaryFolder.root, "rules")
        val rules = ConversationInstructions(directory)
        assertEquals("", rules.read("one"))
        coroutineScope {
            async { rules.write("one", "  原文\n第二行\n") }
            async { rules.write("two", "Other chat") }
        }
        val reloaded = ConversationInstructions(directory)
        assertEquals("  原文\n第二行\n", reloaded.read("one"))
        assertEquals("Other chat", reloaded.read("two"))
        reloaded.write("one", " \n")
        assertEquals("", rules.read("one"))
        assertEquals("Other chat", rules.read("two"))
    }

    @Test fun aForkGetsAnIndependentSnapshot() = runBlocking {
        val rules = ConversationInstructions(temporaryFolder.root)
        rules.write("parent", "Before the fork")
        rules.inherit("parent", "child")
        rules.write("parent", "Parent edit")
        assertEquals("Before the fork", rules.read("child"))
        rules.write("child", "Child edit")
        assertEquals("Parent edit", rules.read("parent"))
        rules.inherit("new-empty-parent", "child")
        assertEquals("", rules.read("child"))
    }

    @Test fun oversizedUtf8EditLeavesThePreviousValueAndSessionIdsStayInsideStorage() = runBlocking {
        val directory = File(temporaryFolder.root, "rules")
        val rules = ConversationInstructions(directory)
        val unusualId = "../other"
        rules.write(unusualId, "Saved")
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { rules.write(unusualId, "字".repeat(ConversationInstructions.MAX_BYTES / 3 + 1)) }
        }
        assertEquals("Saved", rules.read(unusualId))
        assertEquals(listOf("rules"), temporaryFolder.root.list()?.toList())
        assertEquals(1, directory.listFiles()?.size)
    }
}
