package io.github.jackwener.dsh.feature.sessiondetails

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocumentDataTest {
    @org.junit.Test fun defaultOpeningDistinguishesDocumentsAndPackages() {
        for (name in listOf("a.pdf", "b.docx", "c.pptx", "d.xlsx", "e.zip"))
            org.junit.Assert.assertTrue(canPreviewFile(name, "application/octet-stream", false))
        org.junit.Assert.assertTrue(canPreviewFile("a.md", "text/markdown", true))
        org.junit.Assert.assertTrue(canPreviewFile("a.png", "image/png", false))
        org.junit.Assert.assertFalse(canPreviewFile("a.APK", "application/zip", false))
        org.junit.Assert.assertFalse(canPreviewFile("a.bin", "application/octet-stream", false))
    }

    @get:Rule val dir = TemporaryFolder()
    private fun zip(vararg entries: Pair<String, String>) = dir.newFile().apply {
        ZipOutputStream(outputStream()).use { zip ->
            for ((path, body) in entries) {
                zip.putNextEntry(ZipEntry(path)); zip.write(body.toByteArray()); zip.closeEntry()
            }
        }
    }

    @Test fun officeTextReadsRunsAndOrdersSlidesNumerically() {
        fun paragraph(value: String) = "<p><r><t>$value</t></r></p>"
        assertEquals("共享文档", officeText(zip("word/document.xml" to paragraph("共享文档")), false).text)
        val slides = zip("ppt/slides/slide10.xml" to paragraph("末页"), "ppt/slides/slide2.xml" to paragraph("次页"))
        assertEquals("次页\n\n末页", officeText(slides, true).text)
    }

    @Test fun officeRoutesAndRespectsPresentationOrder() {
        assertEquals(DocumentKind.Word, documentKind("报告.DOCX", "application/zip"))
        assertEquals(DocumentKind.Slides, documentKind("deck", "application/vnd.openxmlformats-officedocument.presentationml.presentation"))
        val slides = zip(
            "ppt/presentation.xml" to """<p xmlns:r="urn:r"><sldId id="1" r:id="b"/><sldId id="2" r:id="a"/></p>""",
            "ppt/_rels/presentation.xml.rels" to """<r><Relationship Id="a" Target="slides/slide1.xml"/><Relationship Id="b" Target="slides/slide2.xml"/></r>""",
            "ppt/slides/slide1.xml" to "<p><t>last</t></p>", "ppt/slides/slide2.xml" to "<p><t>first</t><tab/><t>cell</t></p>")
        assertEquals(OfficePreview("first\tcell\n\nlast", false), officeText(slides, true))
        val long = zip("word/document.xml" to ("<p><t>" + "字".repeat(250001) + "</t></p>"))
        assertTrue(officeText(long, false).partial)
    }

    @Test fun csvHandlesQuotesNewlinesAndSparseRows() {
        val preview = csvPreview("\uFEFF序号,备注,数量\r\n1,\"两行\n含,号和\"\"引号\"\"\",12\r\n2,空\r\n3,,4")
        assertFalse(preview.partial)
        assertEquals("两行\n含,号和\"引号\"", preview.table.rows.first()[1])
        assertEquals("", preview.table.rows[1][2])
        assertEquals(listOf(2, 0, 1), preview.table.results("", -1, 2, false))
        assertTrue(csvPreview("a,b\n" + "x,y\n".repeat(1010)).partial)
        assertTrue(csvPreview("a\n\"abc").partial)
    }

    @Test fun zipNavigatesImplicitDirectoriesWithoutExtracting() {
        val file = zip("月报/一月.csv" to "a", "月报/汇总/二月.csv" to "b", "a.txt" to "txt", "../bad" to "bad")
        val index = archiveIndex(file)
        assertEquals(listOf("月报", "a.txt"), index.children("").map { it.name })
        assertEquals(listOf("汇总", "一月.csv"), index.children("月报/").map { it.name })
        assertTrue(index.partial)
        assertEquals(1, dir.root.listFiles()!!.size)
    }

    @Test fun workbookResolvesRelationsRichSharedTextAndBlankCells() {
        val file = zip(
            "xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="book3" Target="/xl/worksheets/sheet3.xml"/></Relationships>""",
            "xl/workbook.xml" to """<workbook xmlns:r="urn:r"><sheets><sheet name="库存" r:id="book3"/></sheets></workbook>""",
            "xl/sharedStrings.xml" to "<sst><si><r><t>蓝</t></r><r><t>莓</t></r></si></sst>",
            "xl/worksheets/sheet3.xml" to """<worksheet><row><c r="A1" t="inlineStr"><is><t>名称</t></is></c><c r="C1" t="inlineStr"><is><t>数量</t></is></c></row><row><c r="A2" t="s"><v>0</v></c><c r="C2"><f>2+3</f><v>5</v></c></row></worksheet>""")
        val ref = workbookSheets(file).single()
        assertEquals("库存", ref.title)
        val result = workbookPreview(file, ref)
        assertEquals(listOf("蓝莓", "", "5"), result.table.rows.single())
        assertEquals("数量", result.table.headings[2])
        assertFalse(result.partial)
    }

    @Test fun malformedWorkbookStopsBeforeParsingDeclarations() {
        val file = zip("xl/_rels/workbook.xml.rels" to "<!DOCTYPE root><root/>")
        assertThrows(IllegalArgumentException::class.java) { workbookSheets(file) }
        assertEquals(DocumentKind.Pdf, documentKind("report.PDF", ""))
        assertEquals(DocumentKind.Workbook, documentKind("材料.xlsx", "application/zip"))
        assertNull(documentKind("unknown", "application/octet-stream"))
    }
}
