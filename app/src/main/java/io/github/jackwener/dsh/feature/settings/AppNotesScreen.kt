package io.github.jackwener.dsh.feature.settings

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.AppNotes
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.service.AppTeaching
import io.github.jackwener.dsh.service.TeachingPhase
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class ExperienceTab(val title: String) { Pending("待确认"), Saved("已保存"), Learn("学习") }

internal data class ExperienceApp(val pkg: String, val label: String)

internal data class ExperienceEntry(val app: ExperienceApp, val note: AppNotes.Note, val pending: Boolean, val stale: Boolean)

internal class ExperienceLibrary(records: List<AppNotes.Note>, notes: AppNotes, label: (String) -> String) {
    val recent = records.groupBy { it.pkg }.flatMap { (pkg, items) ->
        val app = ExperienceApp(pkg, label(pkg))
        items.groupBy { it.appVersion to it.approved }.values.flatMap { version ->
            val pending = notes.isPending(version.first())
            val stale = pending && notes.isStale(version.first())
            version.map { ExperienceEntry(app, it, pending, stale) }
        }
    }.sortedByDescending { maxOf(it.note.createdAt, it.note.lastConfirmedAt) }
    val pending = recent.filter { it.pending }
    val saved = recent.filterNot { it.pending }
    val groups = recent.groupBy { it.app }.entries.sortedWith(
        compareByDescending<Map.Entry<ExperienceApp, List<ExperienceEntry>>> { it.value.size }.thenBy { it.key.label.lowercase() },
    )
}

@HiltViewModel
class AppNotesViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val notes: AppNotes,
    private val repo: SettingsRepository,
) : ViewModel() {
    val reflect = repo.settings.map { it.reflectExperience }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    fun setReflect(on: Boolean) { viewModelScope.launch { repo.setReflectExperience(on) } }

    private val refresh = MutableStateFlow(0)
    fun refreshVersions() { refresh.value++ }

    internal val library = flow { emitAll(notes.all) }.combine(refresh) { records, _ ->
        val manager = context.packageManager
        ExperienceLibrary(records, notes) { pkg ->
            runCatching { manager.getApplicationInfo(pkg, 0).loadLabel(manager).toString() }.getOrDefault(pkg)
        }
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    internal suspend fun approve(id: String) = withContext(Dispatchers.IO) { notes.approve(id) }
    internal suspend fun setEnabled(id: String, enabled: Boolean) = withContext(Dispatchers.IO) { notes.setEnabled(id, enabled) }
    internal suspend fun remove(id: String) = withContext(Dispatchers.IO) { notes.remove(id) }
    internal suspend fun clear(pkg: String?) = withContext(Dispatchers.IO) { if (pkg == null) notes.clearAll() else notes.clear(pkg) }
    internal suspend fun correct(id: String, text: String, goal: String) = withContext(Dispatchers.IO) { notes.correct(id, text, goal) }
    internal suspend fun addTeaching(pkg: String, goal: String, steps: List<String>) = withContext(Dispatchers.IO) {
        notes.addTeaching(pkg, goal, steps)
    }

    override fun onCleared() {
        if (AppTeaching.state.value.phase != TeachingPhase.Idle) AppTeaching.cancel()
    }
}

@Composable
fun AppNotesScreen(open: String?, onBack: () -> Unit, onOpen: (String) -> Unit = {}, vm: AppNotesViewModel = hiltViewModel()) {
    SettingsTheme { AppNotesContent(open, onBack, onOpen, vm) }
}

@Composable
private fun AppNotesContent(open: String?, onBack: () -> Unit, onOpen: (String) -> Unit, vm: AppNotesViewModel) {
    val library by vm.library.collectAsStateWithLifecycle()
    val reflect by vm.reflect.collectAsStateWithLifecycle()
    val teaching by AppTeaching.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var grouped by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(ExperienceTab.Pending) }
    var clear by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf<(() -> Unit)?>(null) }
    var savingLesson by remember { mutableStateOf(false) }
    val isHome = open == null && !grouped
    val inLesson = isHome && teaching.phase != TeachingPhase.Idle
    val tab = if (inLesson) ExperienceTab.Learn else selected
    val group = library?.groups?.firstOrNull { it.key.pkg == open }
    val count = if (open == null) library?.recent.orEmpty().size else group?.value.orEmpty().size
    LifecycleResumeEffect(vm) { vm.refreshVersions(); onPauseOrDispose { } }
    if (open != null && library != null && group == null) LaunchedEffect(open) { onBack() }

    fun leave(action: () -> Unit) {
        if (savingLesson) return
        if (inLesson && AppTeaching.state.value.active) AppTeaching.stop()
        if (inLesson && AppTeaching.state.value.phase == TeachingPhase.Review) discard = action
        else {
            if (inLesson) AppTeaching.cancel()
            action()
        }
    }
    val back: () -> Unit = { if (grouped) grouped = false else leave(onBack) }
    BackHandler(enabled = grouped || inLesson, onBack = back)

    Column(Modifier.fillMaxSize().background(Dsh.colors.bgBase).statusBarsPadding().navigationBarsPadding().imePadding()) {
        DTopBar(when {
            grouped -> "按应用查看"
            open != null -> group?.key?.label ?: open
            else -> stringResource(R.string.settings_agent_experience)
        }, back) {
            if (isHome) {
                if (!inLesson) DButton("按应用", { grouped = true }, variant = BtnVariant.Ghost, size = BtnSize.Sm)
                IconBtn(R.drawable.dsw_info_outline, { help = true }, contentDescription = "学习规则", iconSize = 20.dp)
            } else if (count > 0) {
                DButton(stringResource(if (grouped) R.string.app_notes_clear_all else R.string.app_notes_clear),
                    { clear = true }, variant = BtnVariant.Ghost, size = BtnSize.Sm)
            }
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            if (isHome) {
                if (!inLesson) SettingsCard {
                    SettingsRow("学习新经验", if (reflect) "新经验经你确认后才会使用" else "已停止自动学习，仍可手动示范", divider = false) {
                        ExperienceSwitch("学习新经验", reflect, vm::setReflect)
                    }
                }
                ExperienceTabs(tab, library) { next -> if (next != tab) leave { selected = next } }
            }
            val data = library
            when {
                isHome && tab == ExperienceTab.Learn -> ExperienceTeaching(teaching, vm, savingLesson,
                    onSaving = { savingLesson = it }, onDiscard = { discard = {} }, onSaved = { selected = ExperienceTab.Pending })
                data == null -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { Spinner(20.dp) }
                grouped -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                    if (data.groups.isEmpty()) item { EmptyNote("暂无应用经验") }
                    items(data.groups, key = { it.key.pkg }) { (app, notes) ->
                        SettingsCard {
                            SettingsRow(app.label, app.pkg, onClick = { onOpen(app.pkg) }, divider = false,
                                leading = { ExperienceIcon(app.pkg) }) {
                                Text(stringResource(R.string.app_notes_count, notes.size), style = DshType.xs13, color = Dsh.colors.labelSecondary)
                                DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary)
                            }
                        }
                    }
                }
                else -> key(open, tab) {
                    val rows = if (open != null) group?.value.orEmpty() else if (tab == ExperienceTab.Pending) data.pending else data.saved
                    ExperienceCards(rows, vm, onChange = { if (isHome) selected = it }) {
                        if (isHome) ExperienceEmpty(tab) { selected = ExperienceTab.Learn }
                    }
                }
            }
        }
    }
    if (help) DDialog({ help = false }, "如何学习经验", buttons = { DButton("知道了", { help = false }) }) {
        Text("开启自动学习后，糖点会从任务中整理建议，可能调用模型总结。关闭后仍可手动示范，已保存的经验可以逐条停用。", style = DshType.s14)
        Text("示范只记录所选应用里点击的通用入口，不存输入内容或截图。你可以随时停止，检查后再决定是否保存。", style = DshType.s14)
        Text("应用版本变化后，经验会暂停使用，回到待确认。保存经验不会替你授权操作。", style = DshType.s14)
    }
    if (clear) DDialog({ clear = false }, stringResource(R.string.app_notes_clear_title), buttons = {
        DButton(stringResource(R.string.cancel), { clear = false }, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.app_notes_clear), {
            clear = false
            scope.launch { if (!vm.clear(open)) context.experienceNotice("清空失败，原记录已保留") }
        }, variant = BtnVariant.Danger)
    }) {
        Text(if (open == null) stringResource(R.string.app_notes_clear_all_body, count)
            else stringResource(R.string.app_notes_clear_app_body, group?.key?.label ?: open, count), style = DshType.s14)
    }
    discard?.let { action ->
        DDialog({ discard = null }, "放弃这次示范？", buttons = {
            DButton("继续检查", { discard = null }, variant = BtnVariant.Outline)
            DButton("放弃", { AppTeaching.cancel(); discard = null; action() }, variant = BtnVariant.Danger)
        }) { Text("本次记录的步骤尚未存入待确认，放弃后会清除。", style = DshType.s14) }
    }
}

@Composable
private fun ExperienceTabs(tab: ExperienceTab, data: ExperienceLibrary?, onSelect: (ExperienceTab) -> Unit) {
    Row(Modifier.fillMaxWidth().selectableGroup().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        ExperienceTab.entries.forEach { option ->
            val selected = option == tab
            val count = when (option) {
                ExperienceTab.Pending -> data?.pending?.size
                ExperienceTab.Saved -> data?.saved?.size
                ExperienceTab.Learn -> null
            }
            Column(Modifier.weight(1f).selectable(selected, role = Role.Tab, onClick = { onSelect(option) })
                .heightIn(min = 48.dp).padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                Text(option.title + (count?.let { "  $it" } ?: ""), style = DshType.s14,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) Dsh.colors.selectionAccent else Dsh.colors.labelSecondary)
                Spacer(Modifier.height(5.dp))
                Spacer(Modifier.size(20.dp, 3.dp).then(if (selected) Modifier.background(Dsh.colors.selectionAccent, Radius.sm) else Modifier))
            }
        }
    }
}

@Composable
private fun ExperienceEmpty(tab: ExperienceTab, learn: () -> Unit) {
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DIcon(R.drawable.dsw_skill_outline, size = 28.dp, tint = Dsh.colors.selectionAccent)
            Text("暂无${tab.title}的经验", style = DshType.base16m)
            Text(if (tab == ExperienceTab.Pending) "示范一条常用路线，让糖点记住入口。" else "在待确认中保存后，可在这里启用或停用。",
                style = DshType.xs13, color = Dsh.colors.labelSecondary)
            if (tab == ExperienceTab.Pending) DButton("去示范", learn, variant = BtnVariant.Outline)
        }
    }
}

@Composable
internal fun ExperienceSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Box(Modifier.clearAndSetSemantics {
        contentDescription = label
        role = Role.Switch
        toggleableState = ToggleableState(checked)
        onClick { onChange(!checked); true }
    }) { DSwitch(checked, onChange) }
}

@Composable
internal fun ExperienceIcon(pkg: String, size: Dp = 40.dp) {
    val manager = LocalContext.current.packageManager
    val icon by produceState<ImageBitmap?>(null, pkg) {
        value = withContext(Dispatchers.IO) { runCatching { manager.getApplicationIcon(pkg).toBitmap(112, 112).asImageBitmap() }.getOrNull() }
    }
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        val image = icon
        if (image != null) Image(image, null, Modifier.fillMaxSize())
        else DIcon(R.drawable.dsw_apps_add_outline, size = 22.dp, tint = Dsh.colors.labelSecondary)
    }
}

internal fun Context.experienceNotice(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
