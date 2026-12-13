package io.github.jackwener.dsh.feature.sessiondetails

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import android.widget.Toast
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.workspace.WorkspaceChange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ChangeViewer(
    files: List<DiffFile>, selected: Int, onSelect: (Int) -> Unit, onClose: () -> Unit,
    onOpen: ((String) -> Unit)?, change: WorkspaceChange? = null, busy: Boolean = false,
    footer: @Composable ColumnScope.() -> Unit = {},
) {
    val file = files.getOrNull(selected) ?: return
    val context = LocalContext.current
    val c = Dsh.colors
    CapsulePreview(file.path, onClose, titleOverflow = TextOverflow.MiddleEllipsis, dismissEnabled = !busy) {
        if (files.size > 1) {
            val state = rememberLazyListState(initialFirstVisibleItemIndex = selected)
            LazyRow(Modifier.fillMaxWidth(), state = state, contentPadding = PaddingValues(10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(files) { index, item ->
                    val duplicate = item.patch != null && files.any { it.path == item.path && it.scope != item.scope }
                    val title = item.path + if (duplicate) " · ${item.scope}" else ""
                    Text(title, Modifier.widthIn(max = 205.dp).clip(Radius.md)
                        .background(if (index == selected) c.selectedFill else c.bgModule)
                        .clickable(enabled = !busy) { onSelect(index) }.padding(10.dp, 9.dp),
                        style = DshType.xs13m, color = if (index == selected) c.selectedInk else c.labelSecondary,
                        maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                }
            }
        }
        key(file, change) {
            val model by produceState<DiffDocument?>(null) {
                value = withContext(Dispatchers.Default) { if (change != null) taskDiff(change) else gitDiffDocument(file) }
            }
            val document = model
            var side by remember { mutableIntStateOf(0) }
            var expanded by remember { mutableStateOf(false) }
            val condensed = remember(document) { condensedLines(document?.rows.orEmpty()) }
            val old = change?.beforeText ?: document?.before
            val new = change?.afterText ?: document?.after
            val raw = when (side) {
                1 -> old
                2 -> new
                else -> document?.raw
            }
            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(if (change != null) "本轮记录" else "工作区 · ${file.scope}", Modifier.weight(1f),
                    style = DshType.xs13m, color = c.labelSecondary)
                if (document != null && document.rows.isNotEmpty()) {
                    Text("+${document.added}", style = DshType.s14m, color = c.success)
                    Text("−${document.removed}", style = DshType.s14m, color = c.error)
                }
                if (!raw.isNullOrEmpty()) IconBtn(R.drawable.dsw_copy_outline, {
                    val message = if (raw.length > 380_000) "内容过长，请选择部分文字复制" else try {
                        copyText(context, raw); null
                    } catch (_: RuntimeException) { "复制失败，请选择部分文字复制" }
                    if (message != null) Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                }, contentDescription = if (side == 0) "复制改动" else "复制当前版本")
                if (!file.deleted && onOpen != null) DButton("打开", { onOpen(file.path) }, variant = BtnVariant.Ghost,
                    size = BtnSize.Sm, enabled = !busy)
            }
            if (change != null || document?.rows?.any { it.mark == '+' || it.mark == '-' } == true) {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(10.dp, 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (i in 0..2) {
                        if ((i == 1 && old == null) || (i == 2 && new == null)) continue
                        val label = if (i == 0) "差异" else if (i == 1) "修改前" else "修改后"
                        DButton(label, { side = i }, size = BtnSize.Sm,
                            variant = if (side == i) BtnVariant.Primary else BtnVariant.Ghost)
                    }
                    if (side == 0 && document != null && condensed.size < document.rows.size)
                        DButton(if (expanded) "收起相同内容" else "展开全部", { expanded = !expanded },
                            size = BtnSize.Sm, variant = BtnVariant.Ghost)
                }
            }
            if (document == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (side == 0 && document?.note != null) Text(document.note, Modifier.padding(14.dp),
                style = DshType.xs13, color = c.labelSecondary)
            key(side) {
                if (side != 0) {
                    val source = raw.orEmpty()
                    val chunks = remember(source) { textChunks(source, maxLines = 60, maxCharacters = 6000) }
                    SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
                        LazyColumn(Modifier.fillMaxSize().background(c.codeBlock), contentPadding = PaddingValues(12.dp)) {
                            items(chunks.size) { i -> Text(chunks[i].removeSuffix("\n"), style = DshType.mono12, color = c.labelPrimary) }
                        }
                    }
                } else {
                    val lines = if (expanded) document?.rows.orEmpty() else condensed
                    SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
                        LazyColumn(Modifier.fillMaxSize().background(c.codeBlock), contentPadding = PaddingValues(vertical = 6.dp)) {
                            items(lines.size) { i ->
                                val line = lines[i]
                                val mark = line.mark
                                if (mark == '@') {
                                    Text(line.text, Modifier.fillMaxWidth().background(c.selectedFill)
                                        .clickable(enabled = line.text.startsWith("展开")) { expanded = true }.padding(12.dp, 8.dp),
                                        color = c.selectedInk, style = DshType.mono11)
                                } else {
                                    val tint = when (mark) { '+' -> c.success; '-' -> c.error; else -> c.labelSecondary }
                                    val bg = if (mark == ' ') Color.Transparent else tint.copy(alpha = if (c.isDark) .18f else .11f)
                                    Row(Modifier.fillMaxWidth().background(bg).padding(end = 7.dp, top = 2.dp, bottom = 2.dp)) {
                                        for (n in listOf(line.old, line.new)) Text(n?.toString().orEmpty(), Modifier.width(37.dp),
                                            textAlign = TextAlign.End, color = c.labelSecondary, style = DshType.mono11, maxLines = 1)
                                        Text(mark.toString(), Modifier.width(20.dp), textAlign = TextAlign.Center, color = tint, style = DshType.mono12)
                                        Text(line.text.removeSuffix("\n").removeSuffix("\r"), Modifier.weight(1f),
                                            color = c.labelPrimary, style = DshType.mono12)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        footer()
    }
}
