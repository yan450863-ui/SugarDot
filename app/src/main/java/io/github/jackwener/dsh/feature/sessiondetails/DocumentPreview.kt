package io.github.jackwener.dsh.feature.sessiondetails

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.res.stringResource
import io.github.jackwener.dsh.R
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.capability.tools.DocText
import io.github.jackwener.dsh.core.designsystem.*
import kotlinx.coroutines.*
import java.io.File
import java.io.InputStream
import kotlin.math.roundToInt

private const val previewLimit = 64L * 1024 * 1024

@Composable
private fun <T> PreviewLoad(identity: Any, load: () -> T, show: @Composable (T) -> Unit) = key(identity) {
    val result by produceState<Result<T>?>(null) {
        value = try { Result.success(withContext(Dispatchers.IO) { load() }) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (e: Exception) { Result.failure(e) }
    }
    val current = result
    when {
        current == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        current.isFailure -> PreviewWarning("无法预览，请检查文件是否完整、已加密或超出预览范围")
        else -> show(current.getOrThrow())
    }
}

@Composable
private fun PreviewWarning(text: String) {
    Text(text, Modifier.padding(12.dp), style = DshType.xs13, color = Dsh.colors.labelSecondary)
}

@Composable
internal fun DocumentPreview(kind: DocumentKind, file: File?, stream: (() -> InputStream?)? = null) {
    if (file != null) {
        if (file.length() !in 1..previewLimit) PreviewWarning("仅预览 64 MiB 以内的非空文件")
        else key(file, file.lastModified()) { LocalDocument(kind, file) }
        return
    }
    val context = LocalContext.current
    // A content URI may be a non-seekable pipe. Use only the granted stream and delete the
    // random private copy when closed, including cancellation during copying.
    var temp by remember(stream) { mutableStateOf<File?>(null) }
    var failed by remember(stream) { mutableStateOf(false) }
    LaunchedEffect(stream) {
        var target: File? = null
        try {
            temp = withContext(Dispatchers.IO) {
                val path = File.createTempFile("sd-preview-", ".tmp", context.cacheDir)
                target = path
                requireNotNull(stream?.invoke()).use { input -> path.outputStream().use { output ->
                    val buffer = ByteArray(32768)
                    var total = 0L
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        require(total <= previewLimit)
                        output.write(buffer, 0, read)
                    }
                } }
                path
            }
            awaitCancellation()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
        finally { withContext(NonCancellable + Dispatchers.IO) { target?.delete() } }
    }
    when {
        failed -> PreviewWarning("文件无法读取或超过 64 MiB")
        temp == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> LocalDocument(kind, requireNotNull(temp))
    }
}

@Composable
private fun LocalDocument(kind: DocumentKind, file: File) {
    when (kind) {
        DocumentKind.Word, DocumentKind.Slides -> PreviewLoad(file, { officeText(file, kind == DocumentKind.Slides) }) { doc ->
            val context = LocalContext.current
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                if (doc.partial) Text(stringResource(R.string.sd_preview_truncated), Modifier.weight(1f).padding(start = 12.dp), style = DshType.xs13)
                IconBtn(R.drawable.dsw_copy_outline, { copyText(context, doc.text) }, contentDescription = stringResource(R.string.sd_copy))
            }
            val blocks = remember(doc) { doc.text.chunked(4096) }
            SelectionContainer {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                    items(blocks.size) { i -> Text(blocks[i], style = DshType.base16, color = Dsh.colors.labelPrimary) }
                }
            }
        }
        DocumentKind.Archive -> PreviewLoad(file, { archiveIndex(file) }) { ArchiveBrowser(it) }
        DocumentKind.Pdf -> PdfViewer(file)
        DocumentKind.Workbook -> PreviewLoad(file, { workbookSheets(file) }) { sheets ->
            var current by rememberSaveable { mutableIntStateOf(0) }
            val index = current.coerceIn(sheets.indices)
            LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp), contentPadding = PaddingValues(10.dp)) {
                itemsIndexed(sheets) { i, item -> DButton(item.title, { current = i },
                    variant = if (index == i) BtnVariant.Primary else BtnVariant.Ghost, size = BtnSize.Sm) }
            }
            PreviewLoad(sheets[index], { workbookPreview(file, sheets[index]) }) { SheetViewer(it) }
        }
    }
}

@Composable
private fun ArchiveBrowser(index: ArchiveIndex) {
    var path by rememberSaveable { mutableStateOf("") }
    val entries = remember(path, index) { index.children(path) }
    fun up() { path = path.dropLast(1).substringBeforeLast('/', "").let { if (it.isEmpty()) it else "$it/" } }
    BackHandler(path.isNotEmpty()) { up() }
    val c = Dsh.colors
    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (path.isNotEmpty()) DButton("上一级", ::up, variant = BtnVariant.Ghost, size = BtnSize.Sm)
        Text(path.ifEmpty { "压缩包目录" }, Modifier.weight(1f), style = DshType.s14m, color = c.labelPrimary,
            maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        Text("${entries.size} 项", style = DshType.xs13, color = c.labelSecondary)
    }
    if (index.partial) PreviewWarning("仅显示部分可预览目录项")
    key(path) {
        LazyColumn(Modifier.fillMaxSize()) {
            items(entries.size) { i ->
                val item = entries[i]
                Row(Modifier.fillMaxWidth().pressable({ path += item.name + "/" }, enabled = item.directory,
                    onClickLabel = if (item.directory) "打开文件夹 ${item.name}" else item.name)
                    .padding(14.dp, 13.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(item.name, Modifier.weight(1f).padding(end = 10.dp), style = DshType.s14,
                        color = if (item.directory) c.selectionAccent else c.labelPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    Text(if (item.directory) "文件夹  ›" else if (item.size < 0) "—" else android.text.format.Formatter.formatShortFileSize(LocalContext.current, item.size),
                        style = DshType.xs13, color = c.labelSecondary)
                }
            }
        }
    }
}

internal data class PagePreview(val image: Bitmap, val count: Int)

internal fun loadPage(file: File, page: Int, maxEdge: Int = 2304): PagePreview = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
    PdfRenderer(fd).use { pdf ->
        pdf.openPage(page).use { p ->
            val edge = maxOf(p.width, p.height).coerceAtLeast(1)
            val factor = minOf(3f, maxEdge.toFloat() / edge)
            val image = Bitmap.createBitmap((p.width * factor).roundToInt().coerceAtLeast(1),
                (p.height * factor).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            image.eraseColor(android.graphics.Color.WHITE)
            p.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            PagePreview(image, pdf.pageCount)
        }
    }
}

@Composable
private fun PdfViewer(file: File) {
    var index by rememberSaveable { mutableIntStateOf(0) }
    val number = index + 1
    PreviewLoad(number, { loadPage(file, number - 1) }) { page ->
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        val feedback = rememberFeedback()
        var copying by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Spacer(Modifier.size(48.dp))
            IconBtn(R.drawable.dsw_chevron_left_outline, { index = number - 2 }, enabled = number > 1,
                contentDescription = stringResource(R.string.data_chart_previous), size = 48.dp)
            Text("$number / ${page.count}", style = DshType.xs13m, color = Dsh.colors.labelPrimary)
            IconBtn(R.drawable.dsw_chevron_right_outline, { index = number }, enabled = number < page.count,
                contentDescription = stringResource(R.string.data_chart_next), size = 48.dp)
            IconBtn(R.drawable.dsw_copy_outline, {
                copying = true
                scope.launch {
                    try {
                        val text = withContext(Dispatchers.IO) { DocText.pdf(context, file, number, number).text }
                        ensureActive()
                        if (index + 1 != number) return@launch
                        when {
                            text.isBlank() -> feedback.show(context.getString(R.string.file_preview_page_empty), error = true)
                            text.length > maxChars -> feedback.show(context.getString(R.string.file_preview_page_large), error = true)
                            else -> copyText(context, text)
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { feedback.show(context.getString(R.string.turn_copy_failed), error = true) }
                    finally { copying = false }
                }
            }, enabled = !copying, contentDescription = stringResource(R.string.file_preview_copy_page), size = 48.dp)
        }
        Box(Modifier.fillMaxSize().clip(Radius.md)) {
            val bitmap = page.image
            Image(bitmap.asImageBitmap(), stringResource(R.string.file_preview_page_number, number),
                Modifier.fillMaxSize().imageZoom(bitmap, bitmap.width.toFloat() / bitmap.height),
                contentScale = ContentScale.Fit)
        }
    }
}

@Composable
internal fun CsvViewer(text: String, tab: Boolean) {
    PreviewLoad(text, { csvPreview(text, if (tab) '\t' else ',') }) { SheetViewer(it) }
}

@Composable
private fun SheetViewer(sheet: SheetPreview) {
    val table = sheet.table
    val c = Dsh.colors
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 6.dp)) {
        if (sheet.partial) PreviewWarning("仅预览部分数据，复制和筛选范围限于已加载内容")
        InteractiveTable(table, alwaysShowActions = true) { row, column, _ ->
            Text(if (row == 0) table.headings[column] else table.rows[row - 1][column],
                style = if (row == 0) DshType.xs13m else DshType.xs13, color = c.labelPrimary,
                maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
    }
}
