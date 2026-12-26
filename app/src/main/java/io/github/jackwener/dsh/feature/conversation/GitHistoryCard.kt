package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.engine.*
import io.github.jackwener.dsh.core.workspace.WorkspaceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class GitLanes(val before: List<String>, val lane: Int, val after: List<String>)

internal fun gitLanes(rows: List<GitVersion>): List<GitLanes> {
    val pending = mutableListOf<String>()
    return rows.map { row ->
        val before = pending.toList()
        val lane = pending.indexOf(row.hash).takeIf { it >= 0 } ?: pending.size
        pending.remove(row.hash)
        var insert = lane
        for (parent in row.parents) if (parent !in pending) pending.add(insert++, parent)
        GitLanes(before, lane, pending.toList())
    }
}

@Composable
internal fun GitHistoryCard(repository: WorkspaceRepository, session: String, directory: String?, running: Boolean) {
    val context = LocalContext.current.applicationContext
    var refresh by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<String?>(null) }
    var history by remember { mutableStateOf<GitHistory?>(null) }
    var loading by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) { refresh++; onPauseOrDispose {} }
    LaunchedEffect(refresh, selected, running) {
        loading = true
        try {
            history = withContext(Dispatchers.IO) { readGitHistory(context, repository, session, directory, selected) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            history = GitHistory(message = "工作目录不可读，请检查授权后刷新")
        } finally { loading = false }
    }
    val data = history ?: return
    var showTree by androidx.compose.runtime.saveable.rememberSaveable(session, directory) { mutableStateOf(false) }
    val head = data.versions.firstOrNull { it.current }
    val currentLabel = listOfNotNull(data.branch.takeIf { it.isNotEmpty() }, head?.hash?.take(7)).joinToString(" · ")
    PanelSummary(R.drawable.dsw_branch_outline, "Git 版本树",
        data.message ?: currentLabel, data.versions.size.takeIf { it > 0 }?.let { if (it >= 24) "最近 24 条" else "$it 次提交" },
        workBlue) { showTree = true }
    if (!showTree) return
    Dialog(onDismissRequest = { showTree = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxWidth(.96f).fillMaxHeight(.85f).background(workBase, RoundedCornerShape(24.dp)).padding(14.dp)) {
            Row(Modifier.fillMaxWidth().padding(bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                DIcon(R.drawable.dsw_branch_outline, size = 22.dp, tint = workBlue)
                Text("版本历史", Modifier.weight(1f).padding(start = 8.dp), style = DshType.base16m, color = workInk)
                if (loading) Spinner(16.dp) else IconBtn(R.drawable.dsw_refresh_outline, { refresh++ }, size = 44.dp,
                    iconSize = 18.dp, tint = workMuted, contentDescription = "刷新 Git 历史")
                IconBtn(R.drawable.dsw_close_outline, { showTree = false }, size = 44.dp, iconSize = 18.dp,
                    tint = workMuted, contentDescription = "关闭版本历史")
            }
            var detail by remember(data.folder) { mutableStateOf<String?>(null) }
            var compare by remember(data.folder) { mutableStateOf<String?>(null) }
            var diff by remember(data.folder) { mutableStateOf<Pair<String, String?>?>(null) }
            var action by remember(data.folder) { mutableStateOf<Pair<String, Boolean>?>(null) }
            var receipt by remember(data.folder) { mutableStateOf<String?>(null) }
            action?.let { (hash, branch) ->
                GitVersionAction(repository, session, directory, data.folder, hash, branch) { result ->
                    action = null
                    if (result != null) { receipt = result; refresh++ }
                }
            }
            diff?.let { (hash, base) ->
                var patch by remember(hash, base) { mutableStateOf("正在读取差异…") }
                LaunchedEffect(hash, base) {
                    patch = try {
                        val response = withContext(Dispatchers.IO) {
                            readGitHistory(context, repository, session, directory, data.folder, hash, base)
                        }
                        response?.patch ?: response?.message ?: "请刷新工作目录"
                    } catch (e: CancellationException) { throw e } catch (_: Exception) { "无法读取版本差异" }
                }
                GitPatchDialog(hash, base, patch) { diff = null }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                WorkCard {
                    if (data.folders.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                        var menu by remember { mutableStateOf(false) }
                        val many = data.folders.size > 1
                        Box(Modifier.weight(1f)) {
                            fun label(folder: String) = if (folder == ".") "项目根目录" else folder
                            Text(label(data.folder) + if (many) " ▾" else "", Modifier.fillMaxWidth()
                                .then(if (many) Modifier.pressable({ menu = true }).padding(vertical = 9.dp) else Modifier),
                                style = DshType.xs13m, color = workInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                data.folders.forEach { name ->
                                    DropdownMenuItem(text = { Text(label(name), color = if (data.folder == name) workBlue else workInk) },
                                        onClick = { selected = name; menu = false })
                                }
                            }
                        }
                        if (data.branch.isNotBlank()) Text(if (data.branch == "HEAD") "分离 HEAD" else data.branch,
                            Modifier.widthIn(max = 112.dp).background(workBlue.copy(alpha = .10f), CircleShape)
                                .padding(horizontal = 9.dp, vertical = 4.dp), color = workBlue, style = DshType.xxs12m,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    receipt?.let { Text(it, style = DshType.xs13, color = workBlue) }
                    data.message?.let { Text(it, style = DshType.xs13, color = workMuted) }
                    compare?.let { start ->
                        Text("从 "+start.take(7)+" 对比 · 点另一版本或取消", Modifier.fillMaxWidth()
                            .pressable({ compare = null }).padding(vertical = 8.dp), color = workBlue, style = DshType.xxs12m)
                    }
                    if (head != null) Text("当前 · " + head.hash.take(7) + "  " + head.subject, color = workMuted,
                        style = DshType.xxs12m, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                val lanes = remember(data) { gitLanes(data.versions) }
                val width = (lanes.maxOfOrNull { maxOf(it.lane + 1, it.after.size, it.before.size) } ?: 1).coerceAtMost(5)
                Column(Modifier.fillMaxWidth().background(Dsh.colors.floating, RoundedCornerShape(18.dp)).padding(10.dp)) {
                    data.versions.forEachIndexed { i, row ->
                        val graph = lanes[i]
                        val expanded = detail == row.hash
                        val palette = listOf(workBlue, Color(0xFF28A18C), Color(0xFF9C7ADA), Color(0xFFCE8D49))
                        val surface = Dsh.colors.floating
                        Column(Modifier.fillMaxWidth().drawBehind {
                            val middle = 24.dp.toPx()
                            fun x(index: Int) = (12 + 16 * index.coerceAtMost(4)).dp.toPx()
                            fun edge(a: Int, y: Float, b: Int, bottom: Float, color: Int) {
                                val bend = (y + bottom) / 2
                                val path = Path().apply {
                                    moveTo(x(a), y)
                                    cubicTo(x(a), bend, x(b), bend, x(b), bottom)
                                }
                                drawPath(path, palette[color % palette.size].copy(alpha = .7f), style = Stroke(2.dp.toPx()))
                            }
                            graph.before.forEachIndexed { lane, id ->
                                if (id == row.hash) edge(lane, 0f, lane, middle, lane)
                                else edge(lane, 0f, graph.after.indexOf(id), size.height, lane)
                            }
                            row.parents.forEach { parent ->
                                val to = graph.after.indexOf(parent)
                                edge(graph.lane, middle, to, size.height, to)
                            }
                            val dot = Offset(x(graph.lane), middle)
                            val tint = palette[graph.lane % palette.size]
                            if (row.current) drawCircle(tint.copy(alpha = .2f), 10.dp.toPx(), dot)
                            drawCircle(tint, (if (row.current) 6 else 5).dp.toPx(), dot)
                            if (!row.current) drawCircle(surface, 2.7.dp.toPx(), dot)
                        }.pressable({
                            val start = compare
                            if (start != null) {
                                if (start != row.hash) diff = row.hash to start
                                compare = null
                            } else detail = if (expanded) null else row.hash
                        })
                            .padding(start = (16 * width + 15).dp, top = 10.dp, bottom = 10.dp)) {
                            val tint = palette[graph.lane % palette.size]
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                Text(row.hash.take(7), Modifier.background(tint.copy(.11f), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 6.dp, vertical = 3.dp), color = workInk, style = DshType.xxs12m.copy(fontFamily = FontFamily.Monospace))
                                if (row.current) Text("当前", color = workBlue, style = DshType.xxs12m)
                                Spacer(Modifier.weight(1f))
                                Text(row.date, color = workMuted, style = DshType.xxxs11)
                                DIcon(if (expanded) R.drawable.dsw_chevron_up_outline else R.drawable.dsw_chevron_down_outline, size = 13.dp, tint = workMuted)
                            }
                            Text(row.subject, Modifier.padding(top = 5.dp), color = workInk, style = DshType.s14m,
                                maxLines = if (expanded) 8 else 2, overflow = TextOverflow.Ellipsis)
                            val tag = listOfNotNull(if (row.parents.size > 1) "合并" else if (row.parents.isEmpty()) "初始版本" else null,
                                row.labels.ifBlank { null }).joinToString(" · ")
                            if (tag.isNotEmpty()) Text(tag, Modifier.padding(top = 3.dp), color = workMuted, style = DshType.xxs12m,
                                maxLines = if (expanded) 5 else 1, overflow = TextOverflow.Ellipsis)
                            if (expanded && row.author.isNotEmpty()) Text(row.author, Modifier.padding(top = 4.dp), color = workMuted, style = DshType.xxs12)
                            if (expanded) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("文件差异", Modifier.pressable({ diff = row.hash to null }).padding(vertical = 12.dp),
                                    color = workBlue, style = DshType.xs13m)
                                if (lanes.size > 1) Text("选为起点", Modifier.pressable({ compare = row.hash; detail = null }).padding(vertical = 12.dp),
                                    color = workBlue, style = DshType.xs13m)
                            }
                            if (expanded && !running && !loading) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("新建分支", Modifier.pressable({ action = row.hash to true }).padding(vertical = 10.dp),
                                    color = workBlue, style = DshType.xs13m)
                                Text("恢复副本", Modifier.pressable({ action = row.hash to false }).padding(vertical = 10.dp),
                                    color = workBlue, style = DshType.xs13m)
                            }
                            if (expanded && row.parents.isNotEmpty()) Text("上版  " + row.parents.joinToString(" · ") { it.take(7) },
                                style = DshType.xxxs11, color = workMuted)
                        }
                    }
                }
            }
        }
    }
}
