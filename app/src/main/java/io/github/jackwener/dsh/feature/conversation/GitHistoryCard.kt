package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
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
    var showAll by remember(data.folder) { mutableStateOf(false) }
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
    WorkCard {
        WorkTitle(R.drawable.dsw_branch_outline, "Git · 版本树") {
            if (loading) Text("读取中", style = DshType.xxs12, color = workMuted)
            Box(Modifier.size(36.dp).pressable({ refresh++ }, enabled = !loading), contentAlignment = Alignment.Center) {
                DIcon(R.drawable.dsw_refresh_outline, size = 16.dp, tint = workMuted, contentDescription = "刷新 Git 历史")
            }
        }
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
        val lanes = remember(data) { gitLanes(data.versions) }
        val count = if (showAll) lanes.size else minOf(5, lanes.size)
        val width = (lanes.take(count).maxOfOrNull { maxOf(it.lane + 1, it.after.size, it.before.size) } ?: 1).coerceAtMost(5)
        Column {
            data.versions.take(count).forEachIndexed { i, row ->
                val graph = lanes[i]
                val expanded = detail == row.hash
                val palette = listOf(workBlue, Dsh.colors.success, Dsh.colors.link, workMuted)
                val surface = Dsh.colors.floating
                Column(Modifier.fillMaxWidth().drawBehind {
                    val middle = size.height / 2
                    fun x(index: Int) = (8 + 12 * index.coerceAtMost(4)).dp.toPx()
                    fun edge(a: Int, y: Float, b: Int, bottom: Float, color: Int) {
                        val bend = (y + bottom) / 2
                        val path = Path().apply {
                            moveTo(x(a), y)
                            cubicTo(x(a), bend, x(b), bend, x(b), bottom)
                        }
                        drawPath(path, palette[color % palette.size].copy(alpha = .7f), style = Stroke(1.7.dp.toPx()))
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
                    if (row.current) drawCircle(tint.copy(alpha = .2f), 8.dp.toPx(), dot)
                    drawCircle(tint, (if (row.current) 5 else 4).dp.toPx(), dot)
                    if (!row.current) drawCircle(surface, 2.dp.toPx(), dot)
                }.pressable({
                    val start = compare
                    if (start != null) {
                        if (start != row.hash) diff = row.hash to start
                        compare = null
                    } else detail = if (expanded) null else row.hash
                })
                    .padding(start = (12 * width + 11).dp, top = 7.dp, bottom = 7.dp)) {
                    Text(row.subject, color = workInk, style = DshType.xs13m,
                        maxLines = if (expanded) 8 else 1, overflow = TextOverflow.Ellipsis)
                    val tag = listOfNotNull(if (row.current) "当前" else null,
                        if (row.parents.size > 1) "合并" else null, row.labels.ifBlank { null }).joinToString(" · ")
                    Text(listOf(tag, row.hash.take(7), row.date).filter { it.isNotEmpty() }.joinToString("  "),
                        color = if (row.current) workBlue else workMuted, style = DshType.xxxs11,
                        maxLines = if (expanded) 5 else 1, overflow = TextOverflow.Ellipsis)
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
        if (lanes.size > 5) Text(if (showAll) "收起" else "展开最近 "+lanes.size+" 条",
            Modifier.fillMaxWidth().pressable({ showAll = !showAll }).padding(8.dp), color = workBlue, style = DshType.xxs12m)
    }
}
