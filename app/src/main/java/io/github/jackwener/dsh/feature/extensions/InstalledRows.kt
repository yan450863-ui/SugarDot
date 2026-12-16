package io.github.jackwener.dsh.feature.extensions

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.EmptyNote
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.extensions.ExtPlugin
import io.github.jackwener.dsh.core.extensions.ExtStatus
import io.github.jackwener.dsh.core.extensions.ExtText
import io.github.jackwener.dsh.core.extensions.MarketEntry
import io.github.jackwener.dsh.core.extensions.MarketIndex
import io.github.jackwener.dsh.core.extensions.SkillInfo
import io.github.jackwener.dsh.core.extensions.SkillOrigin
import io.github.jackwener.dsh.feature.settings.MagpiePluginEntry
import io.github.jackwener.dsh.nav.PluginRoute
import io.github.jackwener.dsh.nav.Route
import kotlinx.coroutines.launch

@Composable
internal fun InstalledRows(
    vm: ExtensionsViewModel,
    open: (Route) -> Unit,
    query: String,
    category: String,
    enabledOnly: Boolean,
    updates: Map<String, MarketEntry>,
    listState: LazyListState,
    gateway: List<MagpiePluginEntry>, gatewayBusy: Boolean,
    manage: (String) -> Unit, upgrade: (MagpiePluginEntry) -> Unit,
) {
    val installed by vm.store.list.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val errors by vm.actionErrors.collectAsStateWithLifecycle()
    val skills by vm.skills.skills.collectAsStateWithLifecycle()
    val loadingSkills by vm.skills.loading.collectAsStateWithLifecycle()
    val skillError by vm.skills.error.collectAsStateWithLifecycle()
    val showPlugins = category == "全部" || category == "插件"
    val showSkills = category == "全部" || category == "技能"
    val matches = remember(query) { MarketIndex.matcher(query) }
    val plugins = remember(installed, category, enabledOnly, query, updates) {
        installed?.plugins.orEmpty().filter { plugin ->
            (showPlugins || category == "可更新" && plugin.name in updates) &&
                (!enabledOnly || plugin.enabled) && (query.isBlank() || matches(listOfNotNull(
                    "插件", plugin.name, plugin.displayTitle, plugin.descriptionText, plugin.publisher,
                    plugin.source?.repo, plugin.repository, plugin.tools.joinToString(), plugin.skills.joinToString(),
                ).joinToString(" ").lowercase()))
        }.distinctBy { it.name }
    }
    val visibleSkills = remember(skills, showSkills, enabledOnly, query) {
        if (!showSkills) emptyList() else skills.orEmpty().filter { skill ->
            (!enabledOnly || skill.enabled) && (query.isBlank() || matches(listOfNotNull(
                "技能", skill.name, skill.description, skill.plugin, skill.origin,
                when (skill.origin) {
                    SkillOrigin.BUILTIN -> "内置"
                    SkillOrigin.PLUGIN -> "插件附属"
                    else -> if (skill.editable) "本地导入" else null
                },
            ).joinToString(" ").lowercase()))
        }.distinctBy { it.rowKey }.sortedByDescending { it.editable }
    }
    val managed = gateway.filter {
        (showPlugins || category == "可更新" && it.update != null) && it.matches(query, enabledOnly)
    }
    val total = plugins.size + managed.size + visibleSkills.size
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
        itemsIndexed(plugins, key = { _, plugin -> "plugin:${plugin.name}" }) { index, plugin ->
            val entry = updates[plugin.name]
            val suspended = plugin.suspended != null || plugin.status == ExtStatus.SUSPENDED
            val warning = plugin.malformed || suspended || plugin.status == ExtStatus.FAILED ||
                plugin.status == ExtStatus.INCOMPATIBLE || plugin.status == ExtStatus.WAITING
            val error = errors[plugin.name]?.let { ExtText.error(LocalContext.current, it) }
            InstalledRow(
                index, total, plugin.displayTitle, extensionIcon(plugin.name, entry?.let(MarketDiscovery::category).orEmpty()),
                summary = pluginSummary(plugin, suspended, entry != null), warning = warning, error = error,
                onDetails = { open(PluginRoute(plugin.name)) },
            ) {
                when {
                    plugin.name in busy -> Spinner()
                    entry != null && !plugin.malformed -> UpdateButton(plugin.displayTitle) { vm.install.startMarket(entry, plugin) }
                    warning -> Text("详情", style = DshType.xs13m, color = MarketBlue)
                    else -> InstalledSwitch(plugin.displayTitle, plugin.enabled) { vm.setEnabled(plugin.name, it) }
                }
            }
        }
        itemsIndexed(managed, key = { _, entry -> "gateway:${entry.id}" }) { index, entry ->
            val status = when {
                entry.update != null -> "可更新至 ${entry.update}"
                entry.enabled -> stringResource(R.string.enabled)
                else -> stringResource(R.string.ext_status_disabled)
            }
            InstalledRow(plugins.size + index, total, entry.name,
                if (entry.sources.isNotEmpty()) R.drawable.ext_glass else R.drawable.ext_network,
                summary = listOf("插件", status, entry.version).filter(String::isNotBlank).joinToString(" · "),
                onDetails = { manage(entry.id) }) {
                when {
                    entry.update != null && gatewayBusy -> Spinner()
                    entry.update != null -> UpdateButton(entry.name) { upgrade(entry) }
                    else -> Text(stringResource(R.string.sugar_manage), style = DshType.xs13m, color = MarketBlue)
                }
            }
        }
        itemsIndexed(visibleSkills, key = { _, skill -> skill.rowKey }) { index, skill ->
            InstalledSkill(vm, skill, plugins.size + managed.size + index, total)
        }
        if (showSkills && loadingSkills && skills == null) item("skills-loading") {
            Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) { Spinner() }
        }
        if (showSkills && !loadingSkills) skillError?.let { failure ->
            item("skills-error") {
                Notice(ExtText.error(LocalContext.current, failure), Tone.Warn) {
                    DButton(stringResource(R.string.retry), vm.skills::load, size = BtnSize.Sm, variant = BtnVariant.Outline)
                }
            }
        }
        if (total == 0 && !gatewayBusy && (category == "技能" || installed != null) && (!showSkills || skills != null && skillError == null)) {
            item("empty") {
                val filtered = query.isNotBlank() || enabledOnly
                val text = when (category) {
                    "可更新" -> if (filtered) "没有匹配的可更新插件" else "暂无可用更新"
                    "技能" -> if (filtered) "没有匹配的技能" else "暂无技能"
                    "插件" -> if (filtered) "没有匹配的插件" else "还没有安装插件"
                    else -> if (filtered) "没有匹配的插件或技能" else "暂无插件或技能"
                }
                Box(Modifier.fillMaxWidth().background(Dsh.colors.bgLayer1, RoundedCornerShape(22.dp)),
                    contentAlignment = Alignment.Center) { EmptyNote(text) }
            }
        }
    }
}

@Composable
private fun pluginSummary(plugin: ExtPlugin, suspended: Boolean, hasUpdate: Boolean): String {
    val status = when {
        plugin.malformed -> stringResource(R.string.err_bad_entry_short)
        suspended -> stringResource(R.string.ext_status_suspended)
        plugin.status == ExtStatus.FAILED -> stringResource(R.string.ext_status_failed)
        plugin.status == ExtStatus.INCOMPATIBLE -> stringResource(R.string.ext_status_incompatible)
        plugin.status == ExtStatus.WAITING -> stringResource(R.string.ext_status_waiting)
        plugin.status == ExtStatus.RESTART_PENDING -> stringResource(R.string.ext_status_pending)
        hasUpdate -> "有更新"
        plugin.enabled -> stringResource(R.string.enabled)
        else -> stringResource(R.string.ext_status_disabled)
    }
    return listOfNotNull("插件", status, plugin.version?.takeIf { it.isNotBlank() }).joinToString(" · ")
}

private enum class SkillDialog { Details, Enable, Disable, Delete }

private val SkillInfo.rowKey get() = "skill:$origin:$plugin:$path:$name"
private val SkillInfo.canDelete get() = editable || origin == SkillOrigin.AGENTS && removable

@Composable
private fun InstalledSkill(vm: ExtensionsViewModel, skill: SkillInfo, index: Int, total: Int) {
    var dialog by rememberSaveable { mutableStateOf<SkillDialog?>(null) }
    var working by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val origin = when {
        skill.editable -> "本地导入"
        skill.origin == SkillOrigin.PLUGIN && skill.plugin.isNullOrBlank() -> "插件附属"
        else -> originLabel(skill)
    }
    val status = when {
        skill.origin == SkillOrigin.BUILTIN -> "随应用更新"
        skill.origin == SkillOrigin.PLUGIN -> origin
        skill.enabled -> stringResource(R.string.enabled)
        else -> stringResource(R.string.ext_status_disabled)
    }
    val requestToggle: (Boolean) -> Unit = { dialog = if (it) SkillDialog.Enable else SkillDialog.Disable }
    InstalledRow(index, total, skill.name, extensionIcon(skill.name, "技能包"), "技能 · $status", onDetails = { dialog = SkillDialog.Details }) {
        when {
            working -> Spinner()
            skill.editable -> InstalledSwitch(skill.name, skill.enabled, requestToggle)
            else -> Text(when (skill.origin) {
                SkillOrigin.BUILTIN -> "内置"
                SkillOrigin.PLUGIN -> "只读"
                else -> if (skill.canDelete) "管理" else "只读"
            }, style = DshType.xs13m, color = Dsh.colors.labelSecondary)
        }
    }
    val action = dialog ?: return
    val dismiss = { dialog = null }
    if (action == SkillDialog.Details) {
        DDialog(dismiss, "技能详情", buttons = {
            if (skill.canDelete) DButton("删除技能", { dialog = SkillDialog.Delete }, variant = BtnVariant.Danger, enabled = !working)
            DButton(stringResource(R.string.close), dismiss)
        }) {
            Text(skill.name, style = DshType.base16m, color = Dsh.colors.labelPrimary)
            Text(origin, style = DshType.xs13)
            skillLine(skill)?.let { Text(it, style = DshType.s14) }
            if (skill.editable) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("启用技能", Modifier.weight(1f), style = DshType.s14, color = Dsh.colors.labelPrimary)
                if (working) Spinner() else InstalledSwitch(skill.name, skill.enabled, requestToggle)
            }
        }
        return
    }
    val deleting = action == SkillDialog.Delete
    val enable = action == SkillDialog.Enable
    val verb = stringResource(when {
        deleting -> R.string.delete
        enable -> R.string.ext_enable
        else -> R.string.ext_disable
    })
    DDialog(dismiss, "${verb}技能", buttons = {
        DButton(stringResource(R.string.cancel), dismiss, variant = BtnVariant.Outline)
        DButton(verb, {
            dismiss()
            working = true
            val job = if (deleting) vm.skills.remove(skill.name) else vm.skills.setEnabled(skill.name, enable)
            scope.launch {
                job.join()
                working = false
            }
        }, enabled = !working && (if (deleting) skill.canDelete else skill.editable && skill.enabled != enable),
            variant = if (deleting) BtnVariant.Danger else BtnVariant.Primary)
    }) {
        val message = if (deleting) {
            val allSkills by vm.skills.skills.collectAsStateWithLifecycle()
            val count = allSkills.orEmpty().count { it.name == skill.name && it.canDelete }
            if (count > 1) "本机有 $count 个同名技能，删除「${skill.name}」会一并移除这些技能文件。确认删除？"
            else "删除技能「${skill.name}」？将移除本机的技能文件。"
        } else "确认$verb「${skill.name}」？"
        Text(message, style = DshType.s14)
    }
}

@Composable
private fun InstalledRow(
    index: Int,
    total: Int,
    title: String,
    @DrawableRes icon: Int,
    summary: String,
    warning: Boolean = false,
    error: String? = null,
    onDetails: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    val colors = Dsh.colors
    val compact = LocalConfiguration.current.screenWidthDp <= 365
    val top = if (index == 0) 22.dp else 0.dp
    val bottom = if (index == total - 1) 22.dp else 0.dp
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(top, top, bottom, bottom)).background(colors.bgLayer1)) {
        if (index > 0) HorizontalDivider(Modifier.padding(start = if (compact) 59.dp else 73.dp, end = 15.dp), Hairline, colors.borderL2)
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "查看详情", onClick = onDetails)
            .heightIn(min = 83.dp).padding(start = if (compact) 10.dp else 15.dp, end = if (compact) 10.dp else 13.dp,
                top = 13.dp, bottom = 13.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(icon), null, Modifier.size(if (compact) 40.dp else 46.dp).clip(RoundedCornerShape(if (compact) 12.dp else 14.dp)))
            Column(Modifier.weight(1f).padding(start = if (compact) 9.dp else 12.dp, end = if (compact) 4.dp else 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = DshType.base16, fontSize = if (compact) 15.sp else 16.sp, fontWeight = FontWeight(650),
                    color = colors.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(summary, style = if (compact) DshType.xxs12 else DshType.xs13, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (warning) colors.warnLabel else colors.labelSecondary)
                if (error != null) Text(error, style = DshType.xxs12, color = colors.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            trailing()
        }
    }
}

@Composable
private fun InstalledSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val offset by animateDpAsState(if (checked) 17.dp else 0.dp, label = "开关位置")
    Box(Modifier.size(48.dp).semantics { contentDescription = label }
        .toggleable(checked, role = Role.Switch, onValueChange = onChange), contentAlignment = Alignment.CenterEnd) {
        Box(Modifier.size(43.dp, 26.dp).background(if (checked) MarketBlue else Dsh.colors.idle, CircleShape).padding(3.dp)) {
            Box(Modifier.offset(x = offset).size(20.dp).background(Color.White, CircleShape))
        }
    }
}

@Composable
private fun UpdateButton(title: String, onClick: () -> Unit) {
    val compact = LocalConfiguration.current.screenWidthDp <= 365
    Box(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "更新$title", onClick = onClick),
        contentAlignment = Alignment.Center) {
        Text("更新", Modifier.widthIn(min = if (compact) 54.dp else 62.dp).background(MarketBlue, CircleShape)
            .heightIn(min = 32.dp).padding(horizontal = 10.dp, vertical = 6.dp), textAlign = TextAlign.Center,
            style = if (compact) DshType.xxs12m else DshType.xs13m, fontWeight = FontWeight.SemiBold, color = Color.White)
    }
}
