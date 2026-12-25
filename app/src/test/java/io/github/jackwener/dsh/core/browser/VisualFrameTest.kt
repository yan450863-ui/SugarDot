package io.github.jackwener.dsh.core.browser
import org.junit.Assert.*
import org.junit.Test
class VisualFrameTest {
    @Test fun cleanPublicOnly() {
        assertEquals("https://example.org/a.png",publicLink("https://example.org/a.png"))
        for (raw in listOf("https://127.0.0.1/a","https://user@example.org/","https://example.org/?signature=x","file:///x","https://example.org/login")) assertNull(publicLink(raw))
    }
    @Test fun scopedImagesExpireAndRevoke() {
        val ref=PageImage("a","https://example.org/","https://example.org/2.jpg",1000)
        val id=PageImages.issue(ref)
        assertNull(PageImages.resolve(id,"b",1000)); assertEquals(ref,PageImages.resolve(id,"a",1000))
        assertNull(PageImages.resolve(id,"a",1801000));PageImages.clear("a");assertNull(PageImages.resolve(id,"a",1001))
    }
}
