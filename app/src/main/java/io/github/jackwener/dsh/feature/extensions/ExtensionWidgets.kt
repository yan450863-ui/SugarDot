package io.github.jackwener.dsh.feature.extensions

import io.github.jackwener.dsh.core.designsystem.BoundedBottomSheet
import androidx.compose.ui.res.stringResource
import io.github.jackwener.dsh.core.extensions.ExtensionDraft
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import kotlinx.coroutines.launch

@Composable
internal fun ExtensionTabs(tab: Int, updates: Int, select: (Int) -> Unit) {
    ChoiceStrip(listOf("DSH 市场", stringResource(R.string.ext_installed_tag)), tab, Modifier.fillMaxWidth(), role = Role.Tab,
        showLabels = true, icon = { index, color ->
            DIcon(if (index == 0) R.drawable.dsw_cordis_plugin_outline else R.drawable.dsw_archive_check_outline,
                size = 17.dp, tint = color,
                contentDescription = if (index == 1 && updates > 0) stringResource(R.string.ext_updates_badge, updates) else null)
        }, badge = { index -> if (index != 1 || updates <= 0) null else if (updates > 99) "99+" else updates.toString() },
        onSelect = select)
}

@Composable
internal fun ExtensionSearch(tab: Int, text: String, filtered: Boolean, filter: () -> Unit, change: (String) -> Unit) {
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    val prompt = if (tab == 0) "搜索扩展、作者或功能" else "搜索已安装的插件和技能"
    Row(Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(17.dp)).background(Dsh.colors.bgLayer1)
        .border(if (focused) 1.dp else Hairline, if (focused) Dsh.colors.actionInk.copy(alpha = .58f) else Dsh.colors.borderL2, RoundedCornerShape(17.dp))
        .heightIn(min = 48.dp).padding(start = 15.dp, end = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        DIcon(R.drawable.dsw_search_outline, size = 17.dp, tint = Dsh.colors.labelSecondary)
        Spacer(Modifier.width(9.dp))
        key(tab) {
            BasicTextField(text, change, Modifier.weight(1f).onFocusChanged { focused = it.isFocused }.semantics { contentDescription = prompt },
                singleLine = true, textStyle = DshType.s14.copy(color = Dsh.colors.labelPrimary), cursorBrush = SolidColor(Dsh.colors.actionInk),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                decorationBox = { field ->
                    Box(Modifier.fillMaxWidth().heightIn(min = 44.dp), contentAlignment = Alignment.CenterStart) {
                        if (text.isEmpty()) Text(prompt, color = Dsh.colors.labelSecondary, style = DshType.xs13, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                })
        }
        if (text.isNotEmpty()) IconBtn(R.drawable.dsw_close_outline, { change("") }, contentDescription = stringResource(R.string.settings_search_clear), size = 48.dp)
        Spacer(Modifier.width(1.dp).height(18.dp).background(Dsh.colors.borderL2))
        IconBtn(R.drawable.dsw_sliders_two_outline, filter, contentDescription = if (filtered) "筛选已开启" else "筛选",
            size = 48.dp, iconSize = 19.dp, tint = if (filtered) Dsh.colors.actionInk else Dsh.colors.labelPrimary)
    }
}

@Composable
internal fun ExtensionCategories(categories: List<String>, selected: String, select: (String) -> Unit) {
    var more by rememberSaveable { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 5.dp, bottom = 4.dp)) {
        val room = maxWidth.value / LocalDensity.current.fontScale
        if (categories.size <= 4 && room >= 210) {
            ChoiceStrip(categories, categories.indexOf(selected), Modifier.fillMaxWidth(), tabs = true, compact = true) { select(categories[it]) }
            return@BoxWithConstraints
        }
        val count = when { room >= 342 -> 6; room >= 290 -> 5; room >= 240 -> 4; else -> 2 }
        val visible = categories.take(count)
        val overflow = categories.drop(count)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = if (overflow.isEmpty()) Arrangement.SpaceAround else Arrangement.SpaceBetween) {
            visible.forEach { label -> Category(label, selected == label) { select(label) } }
            if (overflow.isNotEmpty()) {
                val active = selected in overflow
                Category(if (active) selected else "更多", active, arrow = true) { more = true }
            }
        }
    }
    if (more) ExtensionSheet("全部分类", dismiss = { more = false }) {
        SettingsCard {
            categories.forEachIndexed { i, name ->
                SettingsRow(name, divider = i > 0, onClick = { select(name); more = false }) {
                    if (name == selected) DIcon(R.drawable.dsw_check_outline, tint = Dsh.colors.actionInk, contentDescription = "已选择")
                }
            }
        }
    }
}

@Composable
private fun Category(text: String, active: Boolean, arrow: Boolean = false, click: () -> Unit) {
    val color = if (active) Dsh.colors.actionInk else Dsh.colors.labelSecondary
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Column(Modifier.heightIn(min = 48.dp).pressMotion(source, RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp))
        .selectable(active, source, androidx.compose.material3.ripple(color = Dsh.colors.actionInk), role = Role.Tab, onClick = click)
        .padding(horizontal = 2.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 32.dp)) {
            Text(text, color = color, style = if (active) DshType.xs13m else DshType.xs13, maxLines = 1)
            if (arrow) DIcon(R.drawable.dsw_chevron_down_outline, size = 12.dp, tint = color)
        }
        Box(Modifier.size(20.dp, 3.dp).clip(CircleShape).background(if (active) Dsh.colors.actionInk else Color.Transparent))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExtensionSheet(title: String, dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BoundedBottomSheet(onDismissRequest = dismiss,
        containerColor = Dsh.colors.bgBase) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(title, color = Dsh.colors.labelPrimary, style = DshType.l20)
            content()
        }
    }
}

@Composable
internal fun ExtensionFilters(tab: Int, market: MarketState.State, enabledOnly: Boolean, onDismiss: () -> Unit,
                              onReset: () -> Unit, onApply: (Boolean, Boolean) -> Unit) {
    var first by rememberSaveable(tab) { mutableStateOf(if (tab == 0) market.hideInstalled else enabledOnly) }
    var sort by rememberSaveable { mutableStateOf(market.sortByName) }
    ExtensionSheet("筛选", onDismiss) {
        SettingsCard {
            FilterSwitch(if (tab == 0) "隐藏已安装的扩展" else "只看已启用", first) { first = it }
            if (tab == 0) {
                HDivider(Modifier.padding(start = 18.dp))
                FilterSwitch("按名称排序", sort) { sort = it }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DButton("重置全部", onReset, Modifier.weight(1f), variant = BtnVariant.Outline)
            DButton(stringResource(R.string.apply), { onApply(first, sort) }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun FilterSwitch(title: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 58.dp)
        .toggleable(checked, role = Role.Switch, onValueChange = change).padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, Modifier.weight(1f), style = DshType.base16, color = Dsh.colors.labelPrimary)
        SwitchControl(checked, null, enabled = true)
    }
}

private enum class ExtMenu { Add, More, Create, SkillLink, PluginLink }

@Composable
internal fun ExtensionActions(vm: ExtensionsViewModel = hiltViewModel()) {
    var menu by rememberSaveable { mutableStateOf<ExtMenu?>(null) }
    val market by vm.market.state.collectAsStateWithLifecycle()
    val feedback = rememberFeedback()
    val pickSkill = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { vm.tab.value = 1; vm.importSkillFile(uri) }
    }
    val pickPlugin = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.installFile(uri)
    }
    IconBtn(R.drawable.dsw_plus_outline, { menu = ExtMenu.Add }, contentDescription = "添加扩展", iconSize = 20.dp, tint = Dsh.colors.labelPrimary)
    IconBtn(R.drawable.dsw_ellipsis_outline, { menu = ExtMenu.More }, contentDescription = stringResource(R.string.more_actions), iconSize = 21.dp, tint = Dsh.colors.labelPrimary)
    when (menu) {
        ExtMenu.Add -> ExtensionSheet("添加扩展", { menu = null }) {
            SettingsCard {
                SettingsRow(stringResource(R.string.ext_skills_import), "SKILL.md · ZIP · .skill", divider = false,
                    leading = { SettingsRowIcon(R.drawable.dsw_skill_outline) }, onClick = { menu = null; pickSkill.launch(arrayOf("*/*")) })
                SettingsRow("安装本地插件",
                    leading = { SettingsRowIcon(R.drawable.dsw_folder_open_outline) }, onClick = { menu = null; pickPlugin.launch(arrayOf("*/*")) })
                SettingsRow("从链接导入技能",
                    leading = { SettingsRowIcon(R.drawable.dsw_link_outline) }, onClick = { menu = ExtMenu.SkillLink })
                SettingsRow("从名称或链接安装插件",
                    leading = { SettingsRowIcon(R.drawable.dsw_cordis_plugin_outline) }, onClick = { menu = ExtMenu.PluginLink })
                SettingsRow(stringResource(R.string.ext_create), leading = { SettingsRowIcon(R.drawable.dsw_plus_outline) }, onClick = { menu = ExtMenu.Create })
            }
        }
        ExtMenu.More -> ExtensionSheet("扩展管理", { menu = null }) {
            SettingsCard {
                SettingsRow("刷新市场", if (market.catalogSize > 0) "DSH Desk 社区目录 · ${market.catalogSize} 项" else "DSH Desk 社区目录",
                    divider = false, leading = { SettingsRowIcon(R.drawable.dsw_refresh_outline) },
                    onClick = { menu = null; vm.market.load(refresh = true) })
                SettingsRow("检查更新", leading = { SettingsRowIcon(R.drawable.dsw_archive_check_outline) },
                    onClick = { menu = null; vm.checkMarketUpdates() })
            }
            Text("推荐只收录糖点在安卓上验证过的版本。社区插件由各自的作者维护，安装前请核对来源。",
                color = Dsh.colors.labelSecondary, style = DshType.xs13)
        }
        ExtMenu.Create -> {
            var plugin by rememberSaveable { mutableStateOf(false) }
            var name by rememberSaveable { mutableStateOf("") }
            var description by rememberSaveable { mutableStateOf("") }
            var reply by rememberSaveable { mutableStateOf("") }
            var instructions by rememberSaveable { mutableStateOf("") }
            val body = if (plugin) reply else instructions
            val draft = ExtensionDraft(name.trim(), description, body, plugin)
            val scope = rememberCoroutineScope()
            val saved = stringResource(R.string.saved)
            var saving by remember { mutableStateOf(false) }
            var failed by remember { mutableStateOf<String?>(null) }
            val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
                if (uri != null) {
                    val request = feedback.begin()
                    val job = vm.exportDraft(uri, draft)
                    saving = true
                    failed = null
                    scope.launch {
                        job.join()
                        saving = false
                        if (job.isCancelled) return@launch
                        failed = vm.fileError.value
                        if (failed == null) {
                            menu = null
                            feedback.show(saved, request = request)
                        } else vm.fileError.value = null
                    }
                }
            }
            ExtensionSheet(stringResource(R.string.ext_create), { if (!saving) menu = null }) {
                ChoiceStrip(listOf(stringResource(R.string.ext_skills), stringResource(R.string.ext_plugin_template)),
                    if (plugin) 1 else 0, Modifier.fillMaxWidth(), enabled = { !saving }) { plugin = it == 1 }
                DInput(name, { name = it }, Modifier.fillMaxWidth(), placeholder = stringResource(R.string.ext_draft_name),
                    enabled = !saving, isError = name.isNotBlank() && !draft.validName)
                DInput(description, { description = it }, Modifier.fillMaxWidth(), enabled = !saving, placeholder = stringResource(R.string.ext_draft_description))
                DInput(body, { if (plugin) reply = it else instructions = it }, Modifier.fillMaxWidth(), enabled = !saving, singleLine = false, minLines = 3, maxLines = 8,
                    placeholder = stringResource(if (plugin) R.string.ext_tool_reply else R.string.ext_instructions))
                failed?.let { message ->
                    val sheetFeedback = rememberFeedback()
                    LaunchedEffect(message) { sheetFeedback.show(message, error = true) }
                    Text(message, style = DshType.xs13, color = Dsh.colors.error)
                }
                DButton(stringResource(R.string.ext_export_zip), { save.launch(draft.name + ".zip") }, Modifier.fillMaxWidth(), enabled = draft.valid && !saving)
            }
        }
        ExtMenu.SkillLink -> LinkDialog({ menu = null }, { menu = null; vm.tab.value = 1; vm.skills.preview(it) },
            title = stringResource(R.string.ext_skills_import_url), hint = stringResource(R.string.ext_skills_url_hint))
        ExtMenu.PluginLink -> LinkDialog({ menu = null }, { menu = null; vm.install.start(it) })
        null -> Unit
    }
}
