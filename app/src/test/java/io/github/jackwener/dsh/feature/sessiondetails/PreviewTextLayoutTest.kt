package io.github.jackwener.dsh.feature.sessiondetails

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewTextLayoutTest {
    @Test fun proseAndUnbrokenLinksCanWrap() {
        assertFalse(prefersFixedPreviewLayout("这里是文件内容。\n下一行仍然应使用换行模式。"))
        assertFalse(prefersFixedPreviewLayout("See https://example.test/" + "x".repeat(800) + "\nAnother line."))
    }

    @Test fun treeDiagramsAndAlignedTablesKeepTheirColumns() {
        assertTrue(prefersFixedPreviewLayout("root/\n├── src/\n│   ├── Main.kt\n└── README.md"))
        assertTrue(prefersFixedPreviewLayout("+-----+\n| one |\n+-----+"))
        assertTrue(prefersFixedPreviewLayout("File       Size\napp.txt    1234\nz.md       22"))
        assertTrue(prefersFixedPreviewLayout("Name | Count | Status\na | 2 | Good\nb | 3 | Ready"))
    }

    @Test fun markdownLinksOnlyOpenOrdinaryWebUrls() {
        assertEquals("https://example.test/file?q=1", previewWebLink("https://example.test/file?q=1"))
        for (url in listOf("file:///tmp/a", "report.md", "intent://settings", "javascript:alert(1)", "https://user@example.test/a")) {
            assertNull(previewWebLink(url))
        }
    }
}
