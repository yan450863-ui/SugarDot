package io.github.jackwener.dsh.feature.settings

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.AppNotes
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.service.AppTeaching
import io.github.jackwener.dsh.service.DshAccessibilityService
import io.github.jackwener.dsh.service.TeachingPhase
import io.github.jackwener.dsh.service.TeachingState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ExperienceTeaching(
    state: TeachingState, vm: AppNotesViewModel, saving: Boolean, onSaving: (Boolean) -> Unit,
    onDiscard: () -> Unit, onSaved: () -> Unit,
) {
    var pkg by rememberSaveable { mutableStateOf("") }
    var label by rememberSaveable { mutableStateOf("") }
    var choosing by rememberSaveable { mutableStateOf(false) }
    val app = ExperienceApp(pkg, label)
    val ready = state.phase == TeachingPhase.Idle
    val scroll = key(ready, state.phase == TeachingPhase.Review) { rememberScrollState() }
    Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(bottom = 24.dp)) {
        SettingsCard {
            if (ready) {
                TeachingSetup(app, state.message, choose = { choosing = true })
            } else {
                val title = if (state.packageName == pkg) label else state.packageName
                SettingsRow(title, state.packageName, divider = false, leading = { ExperienceIcon(state.packageName) })
                HDivider(Modifier.padding(horizontal = 16.dp))
                if (state.phase == TeachingPhase.Review) TeachingReview(state, pkg, vm, saving, onSaving, onDiscard, onSaved)
                else TeachingProgress(state)
            }
        }
    }
    if (ready && choosing) TeachingPicker({ choosing = false }) {
        pkg = it.pkg
        label = it.label
        choosing = false
    }
}

@Composable
private fun TeachingSetup(app: ExperienceApp, message: String, choose: () -> Unit) {
    val context = LocalContext.current
    var error by remember(app.pkg, message) { mutableStateOf(message) }
    var connected by remember { mutableStateOf(DshAccessibilityService.instance != null) }
    LifecycleResumeEffect(Unit) {
        connected = DshAccessibilityService.instance != null
        onPauseOrDispose { }
    }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth().background(Dsh.colors.selector, Radius.lg).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DIcon(R.drawable.dsw_skill_outline, size = 32.dp, tint = Dsh.colors.selectionAccent)
            Column {
                Text("教糖点记住常用入口", style = DshType.base16m, fontWeight = FontWeight.SemiBold)
                Text("示范一次，检查步骤后再决定是否保存。", style = DshType.xs13, color = Dsh.colors.labelSecondary)
            }
        }
        SettingsRow(app.label.ifBlank { "选择应用" }, app.pkg.ifBlank { null }, onClick = choose, divider = false,
            leading = { if (app.pkg.isNotBlank()) ExperienceIcon(app.pkg) else DIcon(R.drawable.dsw_apps_add_outline, size = 24.dp) }) {
            DIcon(R.drawable.dsw_chevron_right_outline, tint = Dsh.colors.labelSecondary)
        }
        HDivider()
        TeachingPrivacy()
        Text("开始后请在 20 秒内切换到所选应用。示范最多 90 秒或 12 步。", style = DshType.xs13, color = Dsh.colors.labelSecondary)
        if (error.isNotBlank()) TeachingMessage(error, error = true)
        if (!connected) {
            Text("示范需要糖点的无障碍服务，开启后返回这里手动开始。", style = DshType.xs13, color = Dsh.colors.labelSecondary)
            DButton("打开无障碍设置", {
                runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    .onFailure { error = "请在系统设置中打开糖点的无障碍服务" }
            }, Modifier.fillMaxWidth(), variant = BtnVariant.Outline)
        }
        DButton("开始示范", {
            if (app.pkg.isNotBlank() && AppTeaching.state.value.phase == TeachingPhase.Idle) {
                error = AppTeaching.start(app.pkg, consent = true).orEmpty()
                connected = DshAccessibilityService.instance != null
            }
        }, Modifier.fillMaxWidth(), size = BtnSize.Lg, enabled = app.pkg.isNotBlank(), icon = R.drawable.dsw_play_outline)
    }
}

@Composable
private fun TeachingPrivacy() {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DIcon(R.drawable.dsw_shield_outline, Modifier.padding(top = 2.dp), size = 18.dp, tint = Dsh.colors.selectionAccent)
        Text("只记录所选应用里的通用入口。未识别的点击只在核对时标出位置和次数，不保存内容。不记录输入或截图，可随时暂停或停止。", style = DshType.s14, color = Dsh.colors.labelSecondary)
    }
}

@Composable
private fun TeachingMessage(text: String, error: Boolean = false) {
    Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = DshType.s14,
        color = if (error) Dsh.colors.error else Dsh.colors.labelSecondary)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TeachingProgress(state: TeachingState) {
    val paused = state.phase == TeachingPhase.Paused
    val waiting = state.phase == TeachingPhase.Waiting
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val status = when {
            waiting -> "等待切换应用"
            paused -> "已暂停"
            else -> "示范中"
        }
        Text("$status · 已记录 ${state.stepCount} 步", Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = DshType.base16m, color = if (paused) Dsh.colors.warnLabel else Dsh.colors.selectionAccent)
        LinearProgressIndicator(progress = { state.stepCount / 12f }, modifier = Modifier.fillMaxWidth())
        TeachingMessage(state.message)
        if (state.missedCount > 0) TeachingMessage("有 ${state.missedCount} 次点击未识别，结束后请核对。")
        Text("可在悬浮条上操作，结束后回到糖点检查步骤。", style = DshType.xs13, color = Dsh.colors.labelSecondary)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            DButton("取消", { AppTeaching.cancel() }, variant = BtnVariant.Ghost)
            if (!waiting) DButton(if (paused) "继续" else "暂停", {
                if (paused) AppTeaching.resume() else AppTeaching.pause()
            }, variant = BtnVariant.Outline)
            DButton("结束示范", { AppTeaching.stop() })
        }
        TeachingPrivacy()
    }
}

internal fun TeachingState.reviewSteps(
    pkg: String, current: TeachingState, omitted: Set<Int>, acceptMissing: Boolean = false,
): List<String>? {
    if (this !== current || pkg.isBlank() || pkg != packageName) return null
    return selectedSteps(omitted, acceptMissing)
}

@Composable
private fun MissedClicks(count: Int) {
    Text("此处有 $count 次点击未识别", Modifier.fillMaxWidth().background(Dsh.colors.warnTertiary, Radius.lg).padding(10.dp),
        style = DshType.s14, color = Dsh.colors.warnLabel)
}

@Composable
private fun TeachingReview(
    state: TeachingState, pkg: String, vm: AppNotesViewModel, saving: Boolean, onSaving: (Boolean) -> Unit,
    onDiscard: () -> Unit, onSaved: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember(state) { mutableStateOf("") }
    var omitted by rememberSaveable(state) { mutableStateOf(arrayListOf<Int>()) }
    var acceptMissing by remember(state, omitted) { mutableStateOf(false) }
    val hasGaps = state.missedAfter.isNotEmpty()
    var error by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("检查步骤 · ${state.stepCount} 步", style = DshType.base16m, fontWeight = FontWeight.SemiBold)
        TeachingMessage(state.message)
        Text("取消勾选可去掉多余步骤。只保留通用入口，名称里请勿填写个人信息。", style = DshType.xs13, color = Dsh.colors.labelSecondary)
        Column {
            state.missedAfter[0]?.let { MissedClicks(it) }
            state.steps.forEachIndexed { index, step ->
                val keep = index !in omitted
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(keep, enabled = !saving, role = Role.Checkbox) {
                    omitted = ArrayList(if (it) omitted - index else omitted + index)
                    error = null
                }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("${index + 1}", style = DshType.s14m, color = Dsh.colors.selectionAccent)
                    Text(step, Modifier.weight(1f), style = DshType.base16, color = if (keep) Dsh.colors.labelPrimary else Dsh.colors.labelSecondary)
                    DCheckbox(keep, null)
                }
                state.missedAfter[index + 1]?.let { MissedClicks(it) }
            }
        }
        if (hasGaps) {
            Text("如果缺少关键步骤，请放弃并重新示范。", style = DshType.s14, color = Dsh.colors.labelSecondary)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(acceptMissing, enabled = !saving, role = Role.Checkbox) {
                acceptMissing = it
            }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("我已核对缺失位置，同意只保留勾选的步骤", Modifier.weight(1f), style = DshType.s14)
                DCheckbox(acceptMissing, null)
            }
        }
        Text("经验名称", style = DshType.s14m)
        DInput(name, { name = it; error = null }, Modifier.semantics { contentDescription = "经验名称" },
            placeholder = "例如，查看全部订单", enabled = !saving, isError = name.length > AppNotes.MAX_GOAL_LEN)
        val selected = state.steps.size - omitted.size
        val problem = when {
            pkg != state.packageName || pkg.isBlank() -> "所选应用不匹配，请重新示范。"
            selected == 0 -> "请至少保留一个点击入口。"
            name.length > AppNotes.MAX_GOAL_LEN -> "名称最多 ${AppNotes.MAX_GOAL_LEN} 字。"
            else -> error
        }
        if (problem != null) TeachingMessage(problem, error = true)
        Text("选中 $selected 步 · 另行确认后才会使用", style = DshType.xs13, color = Dsh.colors.labelSecondary)
        DButton(if (saving) "正在存入…" else "存入待确认", {
            val steps = state.reviewSteps(pkg, AppTeaching.state.value, omitted.toSet(), acceptMissing)
            val goal = name.trim()
            error = if (steps == null) "示范已变化，请重新检查。" else AppNotes.teachingProblem(goal, steps)
            if (steps != null && error == null && !saving) {
                onSaving(true)
                scope.launch {
                    try {
                        when (val outcome = vm.addTeaching(pkg, goal, steps)) {
                            is AppNotes.Outcome.Saved -> {
                                if (AppTeaching.state.value === state) AppTeaching.cancel()
                                context.experienceNotice("已存入待确认")
                                onSaved()
                            }
                            is AppNotes.Outcome.Duplicate -> error = "已有相同示范，原经验已保留。"
                            is AppNotes.Outcome.Rejected -> error = outcome.reason
                        }
                    } finally {
                        onSaving(false)
                    }
                }
            }
        }, Modifier.fillMaxWidth(), size = BtnSize.Lg, enabled = !saving && name.isNotBlank() && selected > 0 &&
            name.length <= AppNotes.MAX_GOAL_LEN && pkg.isNotBlank() && pkg == state.packageName && (!hasGaps || acceptMissing))
        DButton("放弃示范", onDiscard, Modifier.fillMaxWidth(), variant = BtnVariant.Ghost, enabled = !saving)
    }
}

@Composable
private fun TeachingPicker(dismiss: () -> Unit, choose: (ExperienceApp) -> Unit) {
    val context = LocalContext.current
    var search by remember { mutableStateOf("") }
    val apps by produceState<List<ExperienceApp>?>(null) {
        value = withContext(Dispatchers.IO) {
            val manager = context.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            runCatching {
                manager.queryIntentActivities(intent, 0).asSequence()
                    .map { it.activityInfo.applicationInfo }
                    .filter { it.packageName != context.packageName && it.packageName != "com.android.systemui" && it.enabled }
                    .distinctBy { it.packageName }
                    .map { ExperienceApp(it.packageName, it.loadLabel(manager).toString()) }
                    .sortedBy { it.label.lowercase() }.toList()
            }.getOrDefault(emptyList())
        }
    }
    val matches = remember(apps, search) {
        val query = search.trim()
        apps?.filter { it.label.contains(query, true) || it.pkg.contains(query, true) }
    }
    Dialog(dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.imePadding().padding(16.dp).widthIn(max = 460.dp).fillMaxWidth().fillMaxHeight(.84f)
            .clip(Radius.panel).background(Dsh.colors.bgLayer1)) {
            DTopBar("选择应用", dismiss)
            DInput(search, { search = it }, Modifier.padding(horizontal = 16.dp).semantics { contentDescription = "搜索应用" },
                placeholder = "搜索应用名称或包名")
            when {
                matches == null -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { Spinner(20.dp) }
                matches.isEmpty() -> EmptyNote(if (search.isBlank()) "没有可供示范的应用" else "没有找到匹配的应用")
                else -> LazyColumn(contentPadding = PaddingValues(vertical = 12.dp)) {
                    items(matches, key = { it.pkg }) { app ->
                        SettingsRow(app.label, app.pkg, onClick = { choose(app) }, divider = false, leading = { ExperienceIcon(app.pkg) })
                    }
                }
            }
        }
    }
}
