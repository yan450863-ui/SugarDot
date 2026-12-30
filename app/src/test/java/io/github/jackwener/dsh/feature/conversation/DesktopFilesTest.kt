package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.remote.*
import org.junit.Assert.*
import org.junit.Test

class DesktopFilesTest {
    @Test fun browserUsesBridgePathOrCurrentFolder() {
        val file = DesktopFile("报告.pdf", "pdf")
        assertEquals("报告.pdf", file.pathIn(""))
        assertEquals("资料/报告.pdf", file.pathIn("资料"))
        val drive = DesktopFile("D:", "folder", path = "@drives/D")
        assertEquals("@drives/D/报告.pdf", file.pathIn(drive.pathIn("@drives")))
        val external = "@drives/D/资料/报告.pdf"
        assertEquals(external, file.copy(path = external).pathIn("资料"))
    }

    @Test fun desktopDepthExcludesDrivePrefixAndKeepsLanLimit() {
        val deep = "a/".repeat(47) + "报告.pdf"
        for (prefix in listOf("", "@drives/D/")) {
            assertEquals("报告.pdf", desktopFileName(prefix + deep))
            assertThrows(LanFailure::class.java) { desktopFileName(prefix + "a/" + deep) }
            assertThrows(LanFailure::class.java) { desktopFileName(prefix + "../报告.pdf") }
        }
        assertThrows(LanFailure::class.java) { desktopFileName("@drives/D:/报告.pdf") }
        assertThrows(LanFailure::class.java) { lanName("a/".repeat(24) + "报告.pdf") }
    }
}
