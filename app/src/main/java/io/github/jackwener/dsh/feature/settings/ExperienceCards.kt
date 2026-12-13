package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.AppNotes
import io.github.jackwener.dsh.core.capability.AppNotes.Note
import io.github.jackwener.dsh.core.capability.AppNotes.Outcome
import io.github.jackwener.dsh.core.capability.RouteTracker
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.service.TeachingSteps
import kotlinx.coroutines.launch

private enum class ExperienceDialog { Detail, Correct, Delete, Reconfirm }

internal fun Note.experienceSteps(): List<String> = when {
    teaching -> steps.map { it.removeSurrounding("点击「", "」") }
    kind != AppNotes.Kind.route -> emptyList()
    AppNotes.routeTarget(text) != null -> text.substringAfter("」：").split('→').map { it.trim() }
    else -> emptyList()
}

internal fun Note.correctedRoute(input: String): String? {
    val labels = input.split('→', '/', '>', '＞', '\n').map { it.trim().removeSurrounding("点击「", "」") }
    val clicks = labels.map { "点击「$it」" }
    if (clicks.any { !TeachingSteps.isSafe(it) }) return null
    return when {
        teaching && labels.size in 1..12 -> clicks.joinToString(" → ")
        !teaching && labels.size in 2..RouteTracker.MAX_STEPS -> AppNotes.routeText(labels)
        else -> null
    }
}

private val Note.title: String get() = goal.ifBlank {
    if (kind == AppNotes.Kind.route) AppNotes.routeTarget(text) ?: kind.zh else kind.zh
}

private val ExperienceEntry.status: String get() = when {
    stale -> "应用版本已变化或未知，已暂停使用"
    pending && !note.enabled -> "待确认 · 保存后仍停用"
    pending && note.teaching -> "你的示范 · 确认后才会使用"
    pending -> "待确认 · 确认后才会使用"
    else -> "${if (note.enabled) "已启用" else "已停用"} · ${if (note.teaching) "你的示范" else "用过 ${note.uses} 次"}"
}

@Composable
internal fun ExperienceCards(
    rows: List<ExperienceEntry>, vm: AppNotesViewModel, onChange: (ExperienceTab) -> Unit, empty: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf<Pair<String, ExperienceDialog>?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }

    fun submit(entry: ExperienceEntry, action: suspend () -> Unit) {
        if (busy != null) return
        busy = entry.note.id
        scope.launch { try { action() } finally { busy = null } }
    }
    fun approve(entry: ExperienceEntry) = submit(entry) {
        val saved = vm.approve(entry.note.id)
        dialog = null
        if (saved == null) {
            vm.refreshVersions()
            context.experienceNotice("未能保存，请检查应用版本和经验内容")
        } else {
            context.experienceNotice(if (saved.enabled) "经验已保存" else "已保存，仍处于停用状态")
            onChange(ExperienceTab.Saved)
        }
    }
    fun remove(entry: ExperienceEntry, message: String) = submit(entry) {
        dialog = null
        context.experienceNotice(if (vm.remove(entry.note.id) != null) message else "未能移除经验，请重试")
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
        if (rows.isEmpty()) item { empty() }
        items(rows, key = { it.note.id }) { entry ->
            val note = entry.note
            ExperienceCard(entry, busy == note.id,
                detail = { dialog = note.id to ExperienceDialog.Detail },
                correct = { dialog = note.id to ExperienceDialog.Correct },
                ignore = { if (note.approved) dialog = note.id to ExperienceDialog.Delete else remove(entry, "已忽略本次建议") },
                save = { if (entry.stale) dialog = note.id to ExperienceDialog.Reconfirm else approve(entry) },
                enable = { enabled -> submit(entry) {
                    if (vm.setEnabled(note.id, enabled) == null) context.experienceNotice("未能更改状态，请重试")
                } },
            )
        }
    }
    val (id, mode) = dialog ?: return
    val entry = rows.firstOrNull { it.note.id == id } ?: return
    val note = entry.note
    val dismiss: () -> Unit = { if (busy == null) dialog = null }
    when (mode) {
        ExperienceDialog.Correct -> ExperienceCorrection(entry, busy != null, dismiss) { text, goal, reject ->
            submit(entry) {
                when (val result = vm.correct(id, text, goal)) {
                    is Outcome.Saved -> {
                        dialog = null
                        context.experienceNotice("已改正，请重新确认")
                        onChange(ExperienceTab.Pending)
                    }
                    is Outcome.Duplicate -> reject("此应用已有相同经验，原记录已保留。")
                    is Outcome.Rejected -> reject(result.reason)
                }
            }
        }
        ExperienceDialog.Detail -> DDialog(dismiss, "经验详情", buttons = {
            DButton("删除", { dialog = id to ExperienceDialog.Delete }, variant = BtnVariant.Danger)
            DButton("改正", { dialog = id to ExperienceDialog.Correct })
        }) {
            ExperienceHeader(entry)
            ExperienceBody(note)
            Text(entry.status, style = DshType.s14, color = if (entry.stale) Dsh.colors.warnLabel else Dsh.colors.labelSecondary)
            Text(listOfNotNull(
                "应用包名  ${note.pkg}",
                "来源  ${if (note.teaching) "你的示范" else "应用经验 · ${note.kind.zh}"}",
                "使用次数  ${note.uses}",
                if (note.lastConfirmedAt > 0L) "最近确认  ${Fmt.relative(context, note.lastConfirmedAt)}" else null,
            ).joinToString("\n"), style = DshType.s14)
        }
        ExperienceDialog.Delete -> DDialog(dismiss, "删除这条经验？", buttons = {
            DButton("取消", dismiss, variant = BtnVariant.Outline)
            DButton("删除", { remove(entry, "经验已删除") }, enabled = busy == null, variant = BtnVariant.Danger)
        }) {
            ExperienceHeader(entry)
            ExperienceBody(note)
            Text("删除后无法恢复。", style = DshType.s14)
        }
        ExperienceDialog.Reconfirm -> DDialog(dismiss, "当前版本仍适用吗？", buttons = {
            DButton("取消", dismiss, variant = BtnVariant.Outline)
            DButton("确认保存", { approve(entry) }, enabled = busy == null)
        }) {
            ExperienceHeader(entry)
            ExperienceBody(note)
            Text("请核对当前版本的入口。${if (!note.enabled) "确认后仍会保持停用。" else "不再适用时，请先改正。"}", style = DshType.s14)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExperienceCard(
    entry: ExperienceEntry, busy: Boolean, detail: () -> Unit, correct: () -> Unit, ignore: () -> Unit,
    save: () -> Unit, enable: (Boolean) -> Unit,
) {
    val colors = Dsh.colors
    SettingsCard {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp)) {
            Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "查看经验详情", onClick = detail),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ExperienceHeader(entry, chevron = true)
                ExperienceBody(entry.note)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val icon = when {
                        entry.stale -> R.drawable.dsw_warning_triangle_outline
                        entry.pending -> R.drawable.dsw_info_outline
                        entry.note.enabled -> R.drawable.dsw_check_circle_outline
                        else -> R.drawable.dsw_pause_outline
                    }
                    val statusColor = if (entry.stale) colors.warnLabel else colors.labelSecondary
                    DIcon(icon, tint = if (!entry.pending && entry.note.enabled) colors.success else statusColor)
                    Text(entry.status, style = DshType.xs13, color = statusColor)
                }
            }
            HDivider(Modifier.padding(top = 14.dp, bottom = 4.dp))
            if (entry.pending) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row {
                        TextButton(onClick = ignore, enabled = !busy) {
                            if (entry.note.approved) Text("删除", style = DshType.s14, color = colors.error)
                            else Text("忽略", style = DshType.s14, color = colors.labelSecondary)
                        }
                        TextButton(onClick = correct, enabled = !busy) { Text("改正", style = DshType.s14m, color = colors.selectionAccent) }
                    }
                    DButton(if (entry.stale) "重新确认" else "保存经验", save, enabled = !busy)
                }
            } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("允许下次参考", Modifier.weight(1f), style = DshType.s14)
                ExperienceSwitch("允许下次参考${entry.note.title}", entry.note.enabled, enable)
            }
        }
    }
}

@Composable
private fun ExperienceHeader(entry: ExperienceEntry, chevron: Boolean = false) {
    val note = entry.note
    val version = note.appVersion.substringBefore(" (").ifBlank { "版本未知" }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ExperienceIcon(note.pkg, 44.dp)
        Column(Modifier.weight(1f)) {
            Text("${entry.app.label} · $version",
                style = DshType.xxs12, color = Dsh.colors.labelSecondary, maxLines = if (chevron) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
            Text(note.title, style = DshType.base16m, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Dsh.colors.labelPrimary,
                maxLines = if (chevron) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
        }
        if (chevron) DIcon(R.drawable.dsw_chevron_right_outline, tint = Dsh.colors.labelTertiary)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExperienceBody(note: Note) {
    val steps = note.experienceSteps()
    if (steps.isEmpty()) Text(note.text, style = DshType.s14, color = Dsh.colors.labelPrimary)
    else FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        steps.forEachIndexed { index, label ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (index > 0) Text("→", style = DshType.s14, color = Dsh.colors.labelSecondary)
                Text(label, Modifier.background(Dsh.colors.selector, Radius.tile).padding(horizontal = 12.dp, vertical = 7.dp),
                    style = DshType.s14m, color = Dsh.colors.selectedInk)
            }
        }
    }
}

@Composable
private fun ExperienceCorrection(
    entry: ExperienceEntry, saving: Boolean, dismiss: () -> Unit, save: (String, String, (String) -> Unit) -> Unit,
) {
    val note = entry.note
    val steps = note.experienceSteps()
    val original = if (steps.isEmpty()) note.text else steps.joinToString(" → ")
    var goal by remember(note) { mutableStateOf(note.goal) }
    var text by remember(note) { mutableStateOf(original) }
    var error by remember { mutableStateOf<String?>(null) }
    DDialog(dismiss, "改正经验", buttons = {
        DButton(stringResource(R.string.cancel), dismiss, variant = BtnVariant.Outline, enabled = !saving)
        DButton("保存修改", {
            val corrected = when {
                text == original -> note.text
                steps.isEmpty() -> text
                else -> note.correctedRoute(text)
            }
            if (corrected == null) {
                val count = if (note.teaching) "1 到 12" else "2 到 ${RouteTracker.MAX_STEPS}"
                error = "请填 $count 个通用入口，例如「我的 / 全部订单」。"
            } else {
                val target = if (!note.teaching && goal == note.goal && goal == steps.lastOrNull()) {
                    AppNotes.routeTarget(corrected) ?: goal
                } else goal
                save(corrected, target) { error = it }
            }
        }, enabled = !saving && (goal.trim() != note.goal || text.trim() != original))
    }) {
        Text(entry.app.label, style = DshType.base16m, color = Dsh.colors.labelPrimary)
        DInput(goal, { goal = it; error = null }, Modifier.semantics { contentDescription = "经验名称" },
            placeholder = if (note.teaching) "经验名称" else "经验名称（选填）", enabled = !saving)
        DInput(text, { text = it; error = null }, Modifier.semantics { contentDescription = "经验内容" },
            placeholder = "经验内容", singleLine = false, minLines = 2, enabled = !saving)
        error?.let { Text(it, style = DshType.s14, color = Dsh.colors.error) }
        if (steps.isNotEmpty()) Text("用箭头、斜杠或换行分隔入口名称。", style = DshType.xs13)
        Text("只填通用入口，不填个人信息。改正后暂停使用，移入待确认。", style = DshType.xs13)
    }
}
