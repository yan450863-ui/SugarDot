package io.github.jackwener.dsh.feature.extensions

import io.github.jackwener.dsh.core.designsystem.BoundedBottomSheet
import androidx.compose.ui.res.stringResource
import io.github.jackwener.dsh.core.extensions.ExtensionDraft
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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

@Composable
internal fun ExtensionTabs(tab: Int, updates: Int, select: (Int) -> Unit) {
    ChoiceStrip(listOf("DSH 市场", "已安装"), tab, Modifier.fillMaxWidth(), role = Role.Tab,
        showLabels = true, icon = { index, color ->
            DIcon(if (index == 0) R.drawable.dsw_cordis_plugin_outline else R.drawable.dsw_archive_check_outline,
                size = 17.dp, tint = color,
                contentDescription = if (index == 1 && updates > 0) "有 $updates 个更新" else null)
        }, badge = { index -> if (index != 1 || updates <= 0) null else if (updates > 99) "99+" else updates.toString() },
        onSelect = select)
}

@Composable
internal fun ExtensionSearch(tab: Int, text: String, filtered: Boolean, filter: () -> Unit, change: (String) -> Unit) {
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    val prompt = if (tab == 0) "搜索扩展、作者或功能" else "搜索已安装的插件和技能"
    Row(Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(17.dp)).background(Dsh.colors.bgLayer1)
        .border(if (focused) 1.dp else Hairline, if (focused) MarketBlue.copy(alpha = .58f) else Dsh.colors.borderL2, RoundedCornerShape(17.dp))
        .heightIn(min = 48.dp).padding(start = 15.dp, end = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        DIcon(R.drawable.dsw_search_outline, size = 17.dp, tint = Dsh.colors.labelSecondary)
        Spacer(Modifier.width(9.dp))
        key(tab) {
            BasicTextField(text, change, Modifier.weight(1f).onFocusChanged { focused = it.isFocused }.semantics { contentDescription = prompt },
                singleLine = true, textStyle = DshType.s14.copy(color = MarketInk), cursorBrush = SolidColor(MarketBlue),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                decorationBox = { field ->
                    Box(Modifier.fillMaxWidth().heightIn(min = 44.dp), contentAlignment = Alignment.CenterStart) {
                        if (text.isEmpty()) Text(prompt, color = Dsh.colors.labelSecondary, style = DshType.xs13, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                })
        }
        if (text.isNotEmpty()) IconBtn(R.drawable.dsw_close_outline, { change("") }, contentDescription = "清空搜索", size = 48.dp)
        Spacer(Modifier.width(1.dp).height(18.dp).background(Dsh.colors.borderL2))
        IconBtn(R.drawable.dsw_sliders_two_outline, filter, contentDescription = if (filtered) "筛选已开启" else "筛选",
            size = 48.dp, iconSize = 19.dp, tint = if (filtered) MarketBlue else MarketInk)
    }
}

@Composable
internal fun ExtensionCategories(categories: List<String>, selected: String, select: (String) -> Unit) {
    var more by rememberSaveable { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 5.dp, bottom = 4.dp)) {
        val room = maxWidth.value / LocalDensity.current.fontScale
        val count = when { categories.size <= 4 -> categories.size; room >= 342 -> 6; room >= 290 -> 5; room >= 240 -> 4; else -> 2 }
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
                    if (name == selected) DIcon(R.drawable.dsw_check_outline, tint = MarketBlue, contentDescription = "已选择")
                }
            }
        }
    }
}

@Composable
private fun Category(text: String, active: Boolean, arrow: Boolean = false, click: () -> Unit) {
    val color = if (active) MarketBlue else Dsh.colors.labelSecondary
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Column(Modifier.heightIn(min = 48.dp).pressMotion(source, RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp))
        .selectable(active, source, androidx.compose.material3.ripple(color = MarketBlue), role = Role.Tab, onClick = click)
        .padding(horizontal = 2.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 32.dp)) {
            Text(text, color = color, style = if (active) DshType.xs13m else DshType.xs13, maxLines = 1)
            if (arrow) DIcon(R.drawable.dsw_chevron_down_outline, size = 12.dp, tint = color)
        }
        Box(Modifier.size(20.dp, 3.dp).clip(CircleShape).background(if (active) MarketBlue else Color.Transparent))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExtensionSheet(title: String, dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BoundedBottomSheet(onDismissRequest = dismiss,
        containerColor = Dsh.colors.bgBase) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(title, color = MarketInk, style = DshType.l20)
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
            SettingsRow(if (tab == 0) "隐藏已安装的扩展" else "只看已启用", divider = false,
                onClick = { first = !first }) { DSwitch(first, { first = it }) }
            if (tab == 0) SettingsRow("按名称排序", onClick = { sort = !sort }) { DSwitch(sort, { sort = it }) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DButton("重置全部", onReset, Modifier.weight(1f), variant = BtnVariant.Outline)
            DButton("应用", { onApply(first, sort) }, Modifier.weight(1f))
        }
    }
}

private enum class ExtMenu { Add, More, Create, SkillLink, PluginLink }

@Composable
internal fun ExtensionActions(vm: ExtensionsViewModel = hiltViewModel()) {
    var menu by rememberSaveable { mutableStateOf<ExtMenu?>(null) }
    val market by vm.market.state.collectAsStateWithLifecycle()
    val pickSkill = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { vm.tab.value = 1; vm.importSkillFile(uri) }
    }
    val pickPlugin = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.installFile(uri)
    }
    IconBtn(R.drawable.dsw_plus_outline, { menu = ExtMenu.Add }, contentDescription = "添加扩展", iconSize = 20.dp, tint = MarketInk)
    IconBtn(R.drawable.dsw_ellipsis_outline, { menu = ExtMenu.More }, contentDescription = "更多操作", iconSize = 21.dp, tint = MarketInk)
    when (menu) {
        ExtMenu.Add -> ExtensionSheet("添加扩展", { menu = null }) {
            SettingsCard {
                SettingsRow("导入技能", "选择 SKILL.md 或技能压缩包", divider = false,
                    leading = { SettingsRowIcon(R.drawable.dsw_skill_outline) }, onClick = { menu = null; pickSkill.launch(arrayOf("*/*")) })
                SettingsRow("安装本地插件", stringResource(R.string.mp_import_hint),
                    leading = { SettingsRowIcon(R.drawable.dsw_folder_open_outline) }, onClick = { menu = null; pickPlugin.launch(arrayOf("*/*")) })
                SettingsRow("从链接导入技能", "支持 GitHub 仓库或 SKILL.md 链接",
                    leading = { SettingsRowIcon(R.drawable.dsw_link_outline) }, onClick = { menu = ExtMenu.SkillLink })
                SettingsRow("从链接安装插件", "支持插件包名或仓库链接",
                    leading = { SettingsRowIcon(R.drawable.dsw_cordis_plugin_outline) }, onClick = { menu = ExtMenu.PluginLink })
                SettingsRow(stringResource(R.string.ext_create), leading = { SettingsRowIcon(R.drawable.dsw_plus_outline) }, onClick = { menu = ExtMenu.Create })
            }
        }
        ExtMenu.More -> ExtensionSheet("扩展管理", { menu = null }) {
            SettingsCard {
                SettingsRow("刷新市场", if (market.catalogSize > 0) "DSH Desk 社区目录 · ${market.catalogSize} 项" else "DSH Desk 社区目录",
                    divider = false, leading = { SettingsRowIcon(R.drawable.dsw_refresh_outline) },
                    onClick = { menu = null; vm.market.load(refresh = true) })
                SettingsRow("检查更新", "核对已安装插件的来源和版本", leading = { SettingsRowIcon(R.drawable.dsw_archive_check_outline) },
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
            val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
                if (uri != null) {
                    vm.exportDraft(uri, draft)
                    menu = null
                }
            }
            ExtensionSheet(stringResource(R.string.ext_create), { menu = null }) {
                Segmented(listOf(stringResource(R.string.ext_skills), stringResource(R.string.ext_plugin_template)),
                    if (plugin) 1 else 0, { plugin = it == 1 })
                DInput(name, { name = it }, Modifier.fillMaxWidth(), placeholder = stringResource(R.string.ext_draft_name),
                    isError = name.isNotBlank() && !draft.validName)
                DInput(description, { description = it }, Modifier.fillMaxWidth(), placeholder = stringResource(R.string.ext_draft_description))
                DInput(body, { if (plugin) reply = it else instructions = it }, Modifier.fillMaxWidth(), singleLine = false, minLines = 3, maxLines = 8,
                    placeholder = stringResource(if (plugin) R.string.ext_tool_reply else R.string.ext_instructions))
                Text(stringResource(R.string.ext_draft_hint), style = DshType.xs13, color = Dsh.colors.labelSecondary)
                DButton(stringResource(R.string.ext_export_zip), { save.launch(draft.name + ".zip") }, Modifier.fillMaxWidth(), enabled = draft.valid)
            }
        }
        ExtMenu.SkillLink -> LinkDialog({ menu = null }, { menu = null; vm.tab.value = 1; vm.skills.preview(it) },
            title = "从链接导入技能", hint = "粘贴仓库或 SKILL.md 链接")
        ExtMenu.PluginLink -> LinkDialog({ menu = null }, { menu = null; vm.install.start(it) })
        null -> Unit
    }
}
