package io.github.jackwener.dsh.feature.sessiondetails

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocumentDataTest {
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
        assertEquals("共享文档", officeText(zip("word/document.xml" to paragraph("共享文档")), false))
        val slides = zip("ppt/slides/slide10.xml" to paragraph("末页"), "ppt/slides/slide2.xml" to paragraph("次页"))
        assertEquals("次页\n\n末页", officeText(slides, true))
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
