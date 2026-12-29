package io.github.jackwener.dsh.feature.settings

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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

internal enum class ExperienceTab(val title: Int) {
    Experience(R.string.experience_ui_tab), Learn(R.string.experience_ui_learn)
}

internal data class ExperienceApp(val pkg: String, val label: String)

internal data class ExperienceEntry(val app: ExperienceApp, val note: AppNotes.Note) {
    val pending get() = !note.approved
}

internal data class ExperienceGroup(val app: ExperienceApp, val rows: List<ExperienceEntry>) {
    val pendingCount = rows.count { it.pending }
}

internal class ExperienceLibrary(records: List<AppNotes.Note>, label: (String) -> String) {
    val count = records.size
    val groups = records.groupBy { it.pkg }.map { (pkg, notes) ->
        val app = ExperienceApp(pkg, label(pkg))
        val rows = notes.sortedWith(compareBy<AppNotes.Note> { it.approved }
            .thenByDescending { maxOf(it.createdAt, it.lastConfirmedAt) })
        ExperienceGroup(app, rows.map { ExperienceEntry(app, it) })
    }.sortedWith(compareByDescending<ExperienceGroup> { it.rows.size }
        .thenBy { it.app.label.lowercase() }.thenBy { it.app.pkg })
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
    fun refreshLabels() { refresh.value++ }

    internal val library = flow { emitAll(notes.all) }.combine(refresh) { records, _ ->
        val manager = context.packageManager
        ExperienceLibrary(records) { pkg ->
            runCatching { manager.getApplicationInfo(pkg, 0).loadLabel(manager).toString() }.getOrDefault(pkg)
        }
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    internal suspend fun approve(note: AppNotes.Note) = withContext(Dispatchers.IO) { notes.approve(note.id, note) }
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
    var selected by rememberSaveable(open) { mutableStateOf(ExperienceTab.Experience) }
    var clear by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf<(() -> Unit)?>(null) }
    var savingLesson by remember { mutableStateOf(false) }
    val inLesson = teaching.phase != TeachingPhase.Idle
    val tab = if (inLesson) ExperienceTab.Learn else selected
    val group = library?.groups?.firstOrNull { it.app.pkg == open }
    val count = if (open == null) library?.count ?: 0 else group?.rows.orEmpty().size
    LifecycleResumeEffect(vm) { vm.refreshLabels(); onPauseOrDispose { } }
    if (open != null && library != null && group == null && !inLesson && !savingLesson) LaunchedEffect(open) { onBack() }

    fun leave(action: () -> Unit) {
        if (savingLesson) return
        if (inLesson && AppTeaching.state.value.active) AppTeaching.stop()
        if (inLesson && AppTeaching.state.value.phase == TeachingPhase.Review) discard = action
        else {
            if (inLesson) AppTeaching.cancel()
            action()
        }
    }
    val back: () -> Unit = { leave(onBack) }
    BackHandler(enabled = inLesson || savingLesson, onBack = back)

    Column(Modifier.fillMaxSize().background(Dsh.colors.bgBase).statusBarsPadding().navigationBarsPadding().imePadding()) {
        DTopBar(group?.app?.label ?: open ?: stringResource(R.string.settings_agent_experience), back) {
            if (tab == ExperienceTab.Experience && count > 0) {
                DButton(stringResource(if (open == null) R.string.app_notes_clear_all else R.string.app_notes_clear),
                    { clear = true }, variant = BtnVariant.Ghost, size = BtnSize.Sm)
            }
            IconBtn(R.drawable.dsw_info_outline, { help = true }, contentDescription = "学习规则", iconSize = 20.dp)
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            if (open == null && !inLesson) SettingsCard {
                SettingsRow("学习新经验", if (reflect) "新经验经你确认后才会使用" else "已停止自动学习，仍可手动示范", divider = false) {
                    ExperienceSwitch("学习新经验", reflect, vm::setReflect)
                }
            }
            if (open == null && tab == ExperienceTab.Experience) HostInfoRow()
            ExperienceTabs(tab) { next -> if (next != tab) leave { selected = next } }
            val data = library
            when {
                tab == ExperienceTab.Learn -> ExperienceTeaching(teaching, vm, savingLesson,
                    target = open?.let { group?.app ?: ExperienceApp(it, it) },
                    onSaving = { savingLesson = it }, onDiscard = { discard = {} }, onSaved = { pkg ->
                        selected = ExperienceTab.Experience
                        if (open == null) onOpen(pkg)
                    })
                data == null -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { Spinner(20.dp) }
                open != null -> key(open) { ExperienceCards(group?.rows.orEmpty(), vm) }
                data.groups.isEmpty() -> ExperienceEmpty { selected = ExperienceTab.Learn }
                else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(data.groups, key = { it.app.pkg }) { item ->
                        val (app, notes) = item
                        val pending = item.pendingCount
                        SettingsCard {
                            SettingsRow(app.label, app.pkg, onClick = { onOpen(app.pkg) }, divider = false,
                                leading = { ExperienceIcon(app.pkg) }) {
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(stringResource(R.string.app_notes_count, notes.size), style = DshType.xs13, color = Dsh.colors.labelSecondary)
                                    if (pending > 0) Text(stringResource(R.string.experience_ui_pending, pending),
                                        style = DshType.xxs12, color = Dsh.colors.selectionAccent)
                                }
                                DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary)
                            }
                        }
                    }
                }
            }
        }
    }
    if (help) DDialog({ help = false }, "如何学习经验", buttons = { DButton("知道了", { help = false }) }) {
        Text("模型按任务查找可复用的命令、工具用法和应用操作。", style = DshType.s14)
        Text("自动学习可能调用模型。新做法和更正由你确认后生效。", style = DshType.s14)
        Text("手动示范只记通用入口，不存输入内容和截图。", style = DshType.s14)
    }
    if (clear) DDialog({ clear = false }, stringResource(R.string.app_notes_clear_title), buttons = {
        DButton(stringResource(R.string.cancel), { clear = false }, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.app_notes_clear), {
            clear = false
            scope.launch { if (!vm.clear(open)) context.experienceNotice("清空失败，原记录已保留") }
        }, variant = BtnVariant.Danger)
    }) {
        Text(if (open == null) stringResource(R.string.app_notes_clear_all_body, count)
            else stringResource(R.string.app_notes_clear_app_body, group?.app?.label ?: open, count), style = DshType.s14)
    }
    discard?.let { action ->
        DDialog({ discard = null }, "放弃这次示范？", buttons = {
            DButton("继续检查", { discard = null }, variant = BtnVariant.Outline)
            DButton("放弃", { AppTeaching.cancel(); discard = null; action() }, variant = BtnVariant.Danger)
        }) { Text(stringResource(R.string.experience_ui_discard), style = DshType.s14) }
    }
}

@Composable
private fun ExperienceTabs(tab: ExperienceTab, onSelect: (ExperienceTab) -> Unit) {
    ChoiceStrip(ExperienceTab.entries.map { stringResource(it.title) }, tab.ordinal,
        Modifier.fillMaxWidth().padding(vertical = 6.dp), tabs = true) { onSelect(ExperienceTab.entries[it]) }
}

@Composable
private fun ExperienceEmpty(learn: () -> Unit) {
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DIcon(R.drawable.dsw_skill_outline, size = 28.dp, tint = Dsh.colors.selectionAccent)
            Text("暂无应用经验", style = DshType.base16m)
            Text("示范一条常用路线，让糖点记住入口。", style = DshType.xs13, color = Dsh.colors.labelSecondary)
            DButton("去示范", learn, variant = BtnVariant.Outline)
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
