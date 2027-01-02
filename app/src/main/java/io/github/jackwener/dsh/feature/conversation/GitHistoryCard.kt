package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.engine.*
import io.github.jackwener.dsh.core.session.GitStatus
import io.github.jackwener.dsh.core.workspace.WorkspaceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun GitHistoryCard(repository: WorkspaceRepository, session: String, directory: String?, running: Boolean,
    report: GitStatus?) {
    val context = LocalContext.current.applicationContext
    var refresh by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<String?>(null) }
    var history by remember { mutableStateOf<GitHistory?>(null) }
    var loading by remember { mutableStateOf(false) }
    var showTree by androidx.compose.runtime.saveable.rememberSaveable(session, directory) { mutableStateOf(false) }
    var versions by androidx.compose.runtime.saveable.rememberSaveable(session, directory) { mutableStateOf(false) }
    val overview = report != null && !versions
    val readHistory = report == null || (showTree && versions)
    LifecycleResumeEffect(Unit) { refresh++; onPauseOrDispose {} }
    LaunchedEffect(refresh, selected, running, readHistory) {
        if (!readHistory) return@LaunchedEffect
        loading = true
        try {
            history = withContext(Dispatchers.IO) { readGitHistory(context, repository, session, directory, selected) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            history = GitHistory(message = "工作目录不可读，请检查授权后刷新")
        } finally { loading = false }
    }
    if (report != null) GitStatusSummary(report) { versions = false; showTree = true }
    else {
        val data = history ?: return
        val head = data.versions.firstOrNull { it.current }
        val currentLabel = listOfNotNull(data.branch.takeIf { it.isNotEmpty() }, head?.hash?.take(7)).joinToString(" · ")
        PanelSummary(R.drawable.dsw_branch_outline, "Git 版本树",
            data.message ?: currentLabel, data.versions.size.takeIf { it > 0 }?.let { if (it >= 24) "最近 24 条" else "$it 次提交" },
            workBlue) { versions = true; showTree = true }
    }
    if (!showTree) return
    Dialog(onDismissRequest = { showTree = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxWidth(.96f).fillMaxHeight(.85f).then(if (overview) Modifier.wrapContentHeight() else Modifier)
            .background(workBase, RoundedCornerShape(24.dp)).padding(14.dp)) {
            Row(Modifier.fillMaxWidth().padding(bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                if (report != null) {
                    WorkTabs(listOf(stringResource(R.string.git_panel_status), stringResource(R.string.git_panel_history)),
                        if (overview) 0 else 1, Modifier.weight(1f)) { versions = it == 1 }
                } else {
                    DIcon(R.drawable.dsw_branch_outline, size = 22.dp, tint = workBlue)
                    Text(stringResource(R.string.git_panel_history), Modifier.weight(1f).padding(start = 8.dp),
                        style = DshType.base16m, color = workInk)
                }
                if (!overview) {
                    if (loading) Spinner(16.dp) else IconBtn(R.drawable.dsw_refresh_outline, { refresh++ }, size = 44.dp,
                        iconSize = 18.dp, tint = workMuted, contentDescription = stringResource(R.string.git_panel_refresh))
                }
                IconBtn(R.drawable.dsw_close_outline, { showTree = false }, size = 44.dp, iconSize = 18.dp,
                    tint = workMuted, contentDescription = stringResource(R.string.close))
            }
            if (report != null && overview) {
                GitStatusDetails(report)
                return@Column
            }
            val data = history ?: run {
                if (!loading) Text(stringResource(R.string.git_panel_no_history), style = DshType.xs13, color = workMuted)
                return@Column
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
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                WorkCard(Modifier.heightIn(max = 144.dp).verticalScroll(rememberScrollState())) {
                    if (data.folders.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                        var menu by remember { mutableStateOf(false) }
                        val many = data.folders.size > 1
                        Box(Modifier.weight(1f)) {
                            fun label(folder: String) = if (folder == ".") "项目根目录" else folder
                            Text(label(data.folder) + if (many) " ▾" else "", Modifier.fillMaxWidth()
                                .then(if (many) Modifier.pressable({ menu = true }).padding(vertical = 9.dp) else Modifier),
                                style = DshType.xs13m, color = workInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            DMenu(expanded = menu, onDismiss = { menu = false }) {
                                data.folders.forEach { name ->
                                    MenuItem(label(name), { selected = name; menu = false }, selected = data.folder == name)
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
                }
                if (data.versions.isNotEmpty()) key(data.folder, data.versions) {
                    GitTree(data.versions, Modifier.weight(1f)) { hash ->
                        val start = compare
                        if (start == null) detail = hash else {
                            if (start != hash) diff = hash to start
                            compare = null
                        }
                    }
                }
                data.versions.firstOrNull { it.hash == detail }?.let { row ->
                    Dialog(onDismissRequest = { detail = null }) {
                        WorkCard(Modifier.verticalScroll(rememberScrollState())) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(row.hash.take(10) + if (row.current) " · 当前" else "", Modifier.weight(1f),
                                    color = workBlue, style = DshType.s14m.copy(fontFamily = FontFamily.Monospace))
                                IconBtn(R.drawable.dsw_close_outline, { detail = null }, size = 44.dp, iconSize = 18.dp,
                                    tint = workMuted, contentDescription = "关闭提交详情")
                            }
                            Text(row.subject, color = workInk, style = DshType.base16m)
                            Text(listOf(row.author, row.date).filter { it.isNotEmpty() }.joinToString(" · "),
                                color = workMuted, style = DshType.xs13)
                            if (row.labels.isNotBlank()) Text(row.labels, color = workBlue, style = DshType.xs13m)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("文件差异", Modifier.pressable({ detail = null; diff = row.hash to null }).padding(vertical = 12.dp),
                                    color = workBlue, style = DshType.xs13m)
                                if (data.versions.size > 1) Text("选为起点", Modifier.pressable({ compare = row.hash; detail = null }).padding(vertical = 12.dp),
                                    color = workBlue, style = DshType.xs13m)
                            }
                            if (!running && !loading) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("新建分支", Modifier.pressable({ detail = null; action = row.hash to true }).padding(vertical = 10.dp),
                                    color = workBlue, style = DshType.xs13m)
                                Text("恢复副本", Modifier.pressable({ detail = null; action = row.hash to false }).padding(vertical = 10.dp),
                                    color = workBlue, style = DshType.xs13m)
                            }
                            if (row.parents.isNotEmpty()) Text("父提交  " + row.parents.joinToString(" · ") { it.take(7) },
                                style = DshType.xxxs11, color = workMuted)
                        }
                    }
                }
            }
        }
    }
}
