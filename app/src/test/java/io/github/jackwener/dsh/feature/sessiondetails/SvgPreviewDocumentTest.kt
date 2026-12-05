package io.github.jackwener.dsh.feature.sessiondetails

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class SvgPreviewDocumentTest {
    @Test fun vectorShapesAndLocalReferencesRemainVisible() {
        val image = imageSource("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 40 40"><defs><linearGradient id="paint"/></defs><rect width="40" height="40" fill="url(#paint)"/><text x="2" y="20">你好</text></svg>""")
        assertTrue(image.contains("<rect"))
        assertTrue(image.contains("你好"))
        assertTrue(image.contains("url(#paint)"))
    }

    @Test fun commonSvgWithoutNamespaceStillRendersItsShapes() {
        val image = imageSource("""<svg viewBox="0 0 40 40"><defs><linearGradient id="paint"/></defs><rect width="40" height="40" style="fill:url( '#paint' )"/></svg>""")
        assertTrue(image.contains("xmlns=\"http://www.w3.org/2000/svg\""))
        assertFalse(image.contains("xmlns=\"\""))
        assertTrue(image.contains("url( '#paint' )"))
    }

    @Test fun activeAndExternalContentIsRemoved() {
        val image = imageSource("""<svg xmlns="http://www.w3.org/2000/svg" onload="alert(1)"><script>alert(1)</script><foreignObject><p xmlns="http://www.w3.org/1999/xhtml">unsafe</p></foreignObject><image href="https://example.test/pixel"/><style>@import 'https://example.test/style';</style><rect width="20" height="20" style="fill:url(https://example.test/a)"/><use href="#local"/></svg>""")
        assertFalse(image.contains("script"))
        assertFalse(image.contains("foreignObject"))
        assertFalse(image.contains("onload"))
        assertFalse(image.contains("https://example.test"))
        assertTrue(image.contains("href=\"#local\""))
    }

    @Test(expected = IllegalArgumentException::class)
    fun externalEntitiesAreRejectedBeforeParsing() {
        SvgPreviewDocument.sanitizeXml("""<!DOCTYPE svg [<!ENTITY payload SYSTEM "file:///private/key">]><svg xmlns="http://www.w3.org/2000/svg">&payload;</svg>""")
    }

    @Test(expected = IllegalArgumentException::class)
    fun htmlIsRejected() {
        SvgPreviewDocument.sanitizeXml("<html><body>wrong type</body></html>")
    }

    @Test(expected = IllegalArgumentException::class)
    fun excessivelyNestedSvgDegradesToUnavailable() {
        SvgPreviewDocument.sanitizeXml("<svg>" + "<g>".repeat(100) + "</g>".repeat(100) + "</svg>")
    }

    private fun imageSource(svg: String): String = SvgPreviewDocument.sanitizeXml(svg)

    @Test fun chatDrawingAcceptsSimpleShapesAndRejectsNonDrawingContent() {
        val svg = """<svg viewBox="0 0 40 40"><rect width="40" height="40" fill="#eaf0ff"/><text x="2" y="20">你好</text></svg>"""
        assertTrue(SvgPreviewDocument.sanitizeXml(svg, drawing = true).contains("你好"))
        for (input in listOf("<svg><style/></svg>", "<svg><image/></svg>", "<svg onload='x'/>",
            "<svg><rect fill='url(#paint)'/></svg>", "<svg xmlns:x='urn:foreign'><x:rect/></svg>",
            "<svg>" + "<g>".repeat(9) + "</g>".repeat(9) + "</svg>", "<svg>" + "<g/>".repeat(96) + "</svg>")) {
            assertThrows(IllegalArgumentException::class.java) { SvgPreviewDocument.sanitizeXml(input, drawing = true) }
        }
    }
}
