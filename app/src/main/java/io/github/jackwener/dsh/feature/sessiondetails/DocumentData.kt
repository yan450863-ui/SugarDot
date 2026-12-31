package io.github.jackwener.dsh.feature.sessiondetails

import io.github.jackwener.dsh.core.designsystem.TableData
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.File
import java.io.StringReader
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory

internal enum class DocumentKind { Pdf, Workbook, Archive, Word, Slides }
internal fun documentKind(name: String, mime: String): DocumentKind? = when {
    name.endsWith(".docx", true) || mime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> DocumentKind.Word
    name.endsWith(".pptx", true) || mime == "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> DocumentKind.Slides
    name.endsWith(".xlsx", true) || mime == "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> DocumentKind.Workbook
    name.endsWith(".pdf", true) || mime == "application/pdf" -> DocumentKind.Pdf
    name.endsWith(".zip", true) || mime == "application/zip" -> DocumentKind.Archive
    else -> null
}

internal data class SheetPreview(val table: TableData, val partial: Boolean)
internal data class SheetRef(val title: String, val path: String)
internal data class ArchiveItem(val name: String, val directory: Boolean, val size: Long)
internal data class ArchiveIndex(val entries: List<ArchiveItem>, val partial: Boolean) {
    fun children(prefix: String): List<ArchiveItem> {
        val result = linkedMapOf<String, ArchiveItem>()
        for (entry in entries) {
            if (!entry.name.startsWith(prefix)) continue
            val rest = entry.name.removePrefix(prefix)
            val child = rest.substringBefore('/')
            if (child.isEmpty()) continue
            if ('/' in rest || entry.directory) result["$child/"] = ArchiveItem(child, true, 0)
            else result[child] = entry.copy(name = child)
        }
        return result.values.sortedWith(compareByDescending<ArchiveItem> { it.directory }.thenBy { it.name.lowercase() })
    }
}

internal fun archiveIndex(file: File): ArchiveIndex = ZipFile(file).use { zip ->
    val result = mutableListOf<ArchiveItem>()
    var chars = 0
    for (entry in zip.entries().asSequence().take(5000)) {
        val path = entry.name.replace('\\', '/')
        if (path.length > 2048 || path.startsWith('/') || path.split('/').any { it == ".." || it == "." } || path.any { it.code < 32 }) continue
        chars += path.length
        if (chars > 500_000) break
        result += ArchiveItem(path, entry.isDirectory, entry.size)
    }
    ArchiveIndex(result, result.size < zip.size())
}

private const val maxRows = 1001
private const val maxColumns = 48
private const val maxCell = 2048
internal const val maxChars = 250_000

private fun sheet(rows: List<List<String>>, partial: Boolean): SheetPreview {
    val width = rows.maxOfOrNull { it.size } ?: 0
    require(width > 0) { "没有可预览的数据" }
    fun padded(row: List<String>) = List(width) { row.getOrNull(it).orEmpty() }
    val headings = padded(rows.first()).mapIndexed { i, name -> name.ifBlank { "第 ${i + 1} 列" } }
    return SheetPreview(TableData(headings, rows.drop(1).map(::padded)), partial)
}

internal fun csvPreview(source: String, separator: Char = ','): SheetPreview {
    val rows = mutableListOf<List<String>>()
    val text = source.removePrefix("\uFEFF")
    val field = StringBuilder()
    var row = mutableListOf<String>()
    var quoted = false
    var partial = false
    var i = 0
    fun flush() {
        if (row.size < maxColumns) row += field.toString() else partial = true
        field.setLength(0)
    }
    while (i < text.length && rows.size < maxRows && i < maxChars) {
        val c = text[i++]
        when {
            c == '"' && quoted && text.getOrNull(i) == '"' -> { i++; if (field.length < maxCell) field.append('"') else partial = true }
            c == '"' && (quoted || field.isEmpty()) -> quoted = !quoted
            !quoted && c == separator -> flush()
            !quoted && (c == '\n' || c == '\r') -> {
                if (c == '\r' && text.getOrNull(i) == '\n') i++
                flush(); rows += row; row = mutableListOf()
            }
            field.length < maxCell -> field.append(c)
            else -> partial = true
        }
    }
    if (i == text.length && (field.isNotEmpty() || row.isNotEmpty())) { flush(); rows += row }
    return sheet(rows, partial || quoted || i < text.length)
}

/** OOXML is read locally. Neither formulas nor external relationships are executed. */
internal fun ZipFile.previewXml(path: String, limit: Int = 4 * 1024 * 1024): String {
    val entry = requireNotNull(getEntry(path)) { "缺少工作表数据" }
    require(entry.size in 1..limit.toLong()) { "工作表超过预览大小限制" }
    val bytes = getInputStream(entry).use { io.github.jackwener.dsh.core.workspace.WorkspaceFiles.readLimited(it, limit + 1) }
    require(bytes.size <= limit)
    val xml = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
    require(!xml.contains("<!DOCTYPE", true) && !xml.contains("<!ENTITY", true) && '\u0000' !in xml)
    return xml
}

private fun ZipFile.parsePart(path: String, handler: DefaultHandler, limit: Int = 4 * 1024 * 1024) {
    val xml = previewXml(path, limit)
    val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser().xmlReader
    parser.setEntityResolver { _, _ -> throw SAXException("禁止外部实体") }
    parser.contentHandler = handler
    parser.parse(InputSource(StringReader(xml)))
}

internal fun workbookSheets(file: File): List<SheetRef> = ZipFile(file).use { zip ->
    val targets = mutableMapOf<String, String>()
    zip.parsePart("xl/_rels/workbook.xml.rels", object : DefaultHandler() {
        override fun startElement(uri: String, name: String, q: String, a: Attributes) {
            if (name != "Relationship" || a.getValue("TargetMode") == "External") return
            val raw = a.getValue("Target") ?: return
            val path = if (raw.startsWith('/')) raw.drop(1) else "xl/$raw"
            if (path.startsWith("xl/worksheets/") && ".." !in path && zip.getEntry(path) != null) targets[a.getValue("Id") ?: return] = path
        }
    }, 512 * 1024)
    val sheets = mutableListOf<SheetRef>()
    zip.parsePart("xl/workbook.xml", object : DefaultHandler() {
        override fun startElement(uri: String, name: String, q: String, a: Attributes) {
            if (name != "sheet" || a.getValue("state") in listOf("hidden", "veryHidden")) return
            val id = (0 until a.length).firstOrNull { a.getLocalName(it) == "id" }?.let { a.getValue(it) } ?: return
            sheets += SheetRef(a.getValue("name") ?: "工作表 ${sheets.size + 1}", targets[id] ?: return)
        }
    }, 512 * 1024)
    require(sheets.isNotEmpty()) { "没有可预览的工作表" }
    sheets
}

internal fun workbookPreview(file: File, ref: SheetRef): SheetPreview = ZipFile(file).use { zip ->
    val shared = mutableListOf<String>()
    val value = StringBuilder()
    var reading = false
    var partial = false
    if (zip.getEntry("xl/sharedStrings.xml") != null) zip.parsePart("xl/sharedStrings.xml", object : DefaultHandler() {
        override fun startElement(uri: String, name: String, q: String, a: Attributes) {
            if (name == "si") value.setLength(0)
            reading = name == "t"
        }
        override fun characters(c: CharArray, start: Int, length: Int) { if (reading) value.append(c, start, length) }
        override fun endElement(uri: String, name: String, q: String) {
            reading = false
            if (name == "si") { require(shared.size < 100_000); shared += value.toString() }
        }
    })
    val rows = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    var col = 0
    var type = ""
    var chars = 0
    zip.parsePart(ref.path, object : DefaultHandler() {
        override fun startElement(uri: String, name: String, q: String, a: Attributes) {
            reading = name == "v" || name == "t"
            when (name) {
                "row" -> row = mutableListOf()
                "c" -> {
                    val letters = a.getValue("r")?.takeWhile(Char::isLetter).orEmpty().uppercase()
                    col = if (letters.isEmpty()) row.size else letters.take(4).fold(0) { n, c -> 26 * n + (c - 'A') + 1 } - 1
                    type = a.getValue("t").orEmpty()
                    value.setLength(0)
                }
            }
        }
        override fun characters(c: CharArray, start: Int, length: Int) { if (reading) value.append(c, start, length) }
        override fun endElement(uri: String, name: String, q: String) {
            reading = false
            if (rows.size >= maxRows || chars >= maxChars) { partial = true; return }
            when (name) {
                "c" -> {
                    if (col !in 0 until maxColumns) { partial = true; return }
                    val raw = value.toString()
                    val cell = when (type) {
                        "s" -> raw.toIntOrNull()?.let { shared.getOrNull(it) }.orEmpty()
                        "b" -> if (raw == "1") "是" else "否"
                        else -> raw
                    }
                    while (row.size <= col) row += ""
                    row[col] = cell.take(maxCell)
                    if (cell.length > maxCell) partial = true
                    chars += row[col].length
                }
                "row" -> if (row.isNotEmpty()) rows += row
            }
        }
    })
    sheet(rows, partial)
}

/** Read paragraph text in document or slide order without launching an office application. */
internal data class OfficePreview(val text: String, val partial: Boolean)

private val slidePath = Regex("""ppt/slides/slide\d+\.xml""")
internal fun officeText(file: File, slides: Boolean): OfficePreview = ZipFile(file).use { zip ->
    val parts = if (!slides) listOf("word/document.xml") else slideParts(zip)
    val text = StringBuilder()
    var partial = parts.size > 256
    for (part in parts.take(256)) {
        if (text.length >= maxChars) { partial = true; break }
        zip.parsePart(part, object : DefaultHandler() {
            var capture = false
            override fun startElement(uri: String, name: String, q: String, a: Attributes) {
                capture = name == "t"
                if (text.length < maxChars) when (name) {
                    "tab" -> text.append('\t')
                    "br", "cr" -> text.appendLine()
                }
            }
            override fun characters(chars: CharArray, start: Int, length: Int) {
                if (!capture) return
                val size = minOf(length, maxChars - text.length)
                text.append(chars, start, size)
                if (size < length) partial = true
            }
            override fun endElement(uri: String, name: String, q: String) {
                capture = false
                if (name == "p" && text.length < maxChars) text.appendLine()
            }
        })
        if (text.length < maxChars) text.appendLine()
    }
    OfficePreview(text.toString().trim().also { require(it.isNotEmpty()) }, partial)
}

// PowerPoint keeps the original part numbers when the user reorders slides.
internal fun slideParts(zip: ZipFile): List<String> {
    if (zip.getEntry("ppt/presentation.xml") == null || zip.getEntry("ppt/_rels/presentation.xml.rels") == null) {
        return zip.entries().asSequence().map { it.name }.filter(slidePath::matches)
            .sortedBy { it.substringAfterLast("slide").substringBefore('.').toIntOrNull() }.take(257).toList()
    }
    val targets = mutableMapOf<String, String>()
    zip.parsePart("ppt/_rels/presentation.xml.rels", object : DefaultHandler() {
        override fun startElement(uri: String, name: String, q: String, a: Attributes) {
            if (name != "Relationship" || a.getValue("TargetMode") == "External") return
            val raw = a.getValue("Target") ?: return
            val path = if (raw.startsWith('/')) raw.drop(1) else "ppt/$raw"
            if (slidePath.matches(path)) targets[a.getValue("Id") ?: return] = path
        }
    })
    val parts = mutableListOf<String>()
    zip.parsePart("ppt/presentation.xml", object : DefaultHandler() {
        override fun startElement(uri: String, name: String, q: String, a: Attributes) {
            if (name != "sldId" || parts.size >= 257) return
            val index = (0 until a.length).firstOrNull { a.getLocalName(it) == "id" && a.getURI(it).isNotEmpty() } ?: return
            targets[a.getValue(index)]?.let { parts += it }
        }
    })
    return parts
}
