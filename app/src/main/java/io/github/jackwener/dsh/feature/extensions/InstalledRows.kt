package io.github.jackwener.dsh.feature.extensions

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.EmptyNote
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRowIcon
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.extensions.ExtPlugin
import io.github.jackwener.dsh.core.extensions.ExtStatus
import io.github.jackwener.dsh.core.extensions.ExtText
import io.github.jackwener.dsh.core.extensions.MarketEntry
import io.github.jackwener.dsh.core.extensions.MarketIndex
import io.github.jackwener.dsh.core.extensions.SkillInfo
import io.github.jackwener.dsh.core.extensions.SkillOrigin
import io.github.jackwener.dsh.feature.settings.MagpiePluginEntry
import io.github.jackwener.dsh.feature.settings.summary
import io.github.jackwener.dsh.nav.PluginRoute
import io.github.jackwener.dsh.nav.Route
import io.github.jackwener.dsh.nav.SkillBookRoute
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
    gateway: List<MagpiePluginEntry>, gatewayBusy: Boolean, showEmpty: Boolean,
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
    val (builtins, externalSkills) = remember(skills) { skills.orEmpty().partition { it.origin == SkillOrigin.BUILTIN } }
    val visibleSkills = remember(externalSkills, showSkills, enabledOnly, query) {
        if (!showSkills) emptyList() else externalSkills.filter { skill ->
            (!enabledOnly || skill.enabled) && (query.isBlank() || matches(listOfNotNull(
                "技能", skill.name, skill.description, skill.plugin, skill.origin,
                when (skill.origin) {
                    SkillOrigin.PLUGIN -> "插件附属"
                    else -> if (skill.editable) "本地导入" else null
                },
            ).joinToString(" ").lowercase()))
        }.distinctBy { it.rowKey }.sortedByDescending { it.editable }
    }
    val managed = gateway.filter {
        (showPlugins || category == "可更新" && it.update != null) && it.matches(query, enabledOnly)
    }
    val local by vm.requests.entries.collectAsStateWithLifecycle()
    val requests = local.filter { showPlugins && (!enabledOnly || it.enabled) &&
        (query.isBlank() || matches("magpie 请求插件 ${it.capabilities} ${it.name}".lowercase())) }
    val total = plugins.size + managed.size + visibleSkills.size + requests.size
    val bookVm = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel<SoftwareSkillBookViewModel>()
    val bookEnabled by bookVm.book.enabled.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val showBook = showSkills && (!enabledOnly || bookEnabled) && (query.isBlank() || matchesSkillBook(context, builtins, matches))
    LazyColumn(Modifier.fillMaxSize(), state = listState, verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
        if (showBook) {
            item("skill-book") { SoftwareSkillBookEntry(bookVm, bookEnabled) { open(SkillBookRoute) } }
        }
        if (showPlugins && gatewayBusy && gateway.isEmpty() && !loadingSkills) item("gateway-loading") {
            Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) { Spinner() }
        }
        items(requests, key = { "request:" + it.name }) { plugin ->
            val status = stringResource(if (plugin.enabled) R.string.enabled else R.string.ext_status_disabled)
            InstalledRow(plugin.name, R.drawable.dsw_cordis_plugin_outline, summary = "Magpie · $status · " + plugin.version,
                onDetails = { vm.requests.select(plugin) }) {
                Text(stringResource(R.string.sugar_manage), style = DshType.xs13m, color = Dsh.colors.actionInk)
            }
        }
        items(plugins, key = { plugin -> "plugin:${plugin.name}" }) { plugin ->
            val entry = updates[plugin.name]
            val suspended = plugin.suspended != null || plugin.status == ExtStatus.SUSPENDED
            val warning = plugin.malformed || suspended || plugin.status == ExtStatus.FAILED ||
                plugin.status == ExtStatus.INCOMPATIBLE || plugin.status == ExtStatus.WAITING
            val error = errors[plugin.name]?.let { ExtText.error(LocalContext.current, it) }
            InstalledRow(
                plugin.displayTitle, extensionIcon(entry?.let(MarketDiscovery::category).orEmpty()),
                summary = pluginSummary(plugin, suspended, entry?.installVersion?.version), warning = warning, error = error,
                onDetails = { open(PluginRoute(plugin.name)) },
            ) {
                when {
                    plugin.name in busy -> Spinner()
                    entry != null && !plugin.malformed -> UpdateButton(plugin.displayTitle) { vm.install.startMarket(entry, plugin) }
                    warning -> DIcon(R.drawable.dsw_chevron_right_outline, tint = Dsh.colors.labelSecondary)
                    else -> InstalledSwitch(plugin.displayTitle, plugin.enabled) { vm.setEnabled(plugin.name, it) }
                }
            }
        }
        items(managed, key = { entry -> "gateway:${entry.id}" }) { entry ->
            InstalledRow(entry.name,
                if (entry.sources.isNotEmpty()) R.drawable.dsw_search_outline else R.drawable.dsw_cordis_plugin_outline,
                summary = entry.summary(),
                onDetails = { manage(entry.id) }) {
                when {
                    entry.update != null && gatewayBusy -> Spinner()
                    entry.update != null -> UpdateButton(entry.name) { upgrade(entry) }
                    else -> DIcon(R.drawable.dsw_chevron_right_outline, tint = Dsh.colors.labelSecondary)
                }
            }
        }
        items(visibleSkills, key = { skill -> skill.rowKey }) { skill ->
            InstalledSkill(vm, skill)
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
        if (showEmpty && total == 0 && !showBook && (category == "技能" || !gatewayBusy && installed != null) &&
            (!showSkills || !loadingSkills && skills != null && skillError == null)) {
            item("empty") {
                val filtered = query.isNotBlank() || enabledOnly
                val text = when (category) {
                    "可更新" -> if (filtered) "没有匹配的可更新插件" else "暂无可用更新"
                    "技能" -> if (filtered) "没有匹配的技能" else "暂无技能"
                    "插件" -> if (filtered) "没有匹配的插件" else "还没有安装插件"
                    else -> if (filtered) "没有匹配的插件或技能" else "暂无插件或技能"
                }
                Box(Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center) { EmptyNote(text) }
            }
        }
    }
}

@Composable
private fun pluginSummary(plugin: ExtPlugin, suspended: Boolean, updateVersion: String?): String {
    val status = when {
        plugin.malformed -> stringResource(R.string.err_bad_entry_short)
        suspended -> stringResource(R.string.ext_status_suspended)
        plugin.status == ExtStatus.FAILED -> stringResource(R.string.ext_status_failed)
        plugin.status == ExtStatus.INCOMPATIBLE -> stringResource(R.string.ext_status_incompatible)
        plugin.status == ExtStatus.WAITING -> stringResource(R.string.ext_status_waiting)
        plugin.status == ExtStatus.RESTART_PENDING -> stringResource(R.string.ext_status_pending)
        plugin.status == ExtStatus.ACTIVE -> stringResource(R.string.ext_status_active)
        plugin.enabled -> stringResource(R.string.enabled)
        else -> stringResource(R.string.ext_status_disabled)
    }
    val version = listOfNotNull(plugin.version?.takeIf(String::isNotBlank), updateVersion).joinToString(" → ")
    return listOfNotNull("插件", status, version.takeIf(String::isNotBlank)).joinToString(" · ")
}

private enum class SkillDialog { Details, Enable, Disable, Delete }

private val SkillInfo.rowKey get() = "skill:$origin:$plugin:$path:$name"
private val SkillInfo.canDelete get() = editable || origin == SkillOrigin.AGENTS && removable

@Composable
private fun InstalledSkill(vm: ExtensionsViewModel, skill: SkillInfo) {
    var dialog by rememberSaveable { mutableStateOf<SkillDialog?>(null) }
    var working by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val origin = if (skill.origin == SkillOrigin.PLUGIN && skill.plugin.isNullOrBlank()) "插件附属" else originLabel(skill)
    val status = stringResource(if (skill.enabled) R.string.enabled else R.string.ext_status_disabled)
    val summary = listOf(stringResource(R.string.ext_skills), status, origin).joinToString(" · ")
    val requestToggle: (Boolean) -> Unit = { dialog = if (it) SkillDialog.Enable else SkillDialog.Disable }
    InstalledRow(skill.name, R.drawable.dsw_skill_outline, summary, onDetails = { dialog = SkillDialog.Details }) {
        when {
            working -> Spinner()
            skill.editable -> InstalledSwitch(skill.name, skill.enabled, requestToggle)
            else -> DIcon(R.drawable.dsw_chevron_right_outline, tint = Dsh.colors.labelSecondary)
        }
    }
    val action = dialog ?: return
    val dismiss = { dialog = null }
    if (action == SkillDialog.Details) {
        DDialog(dismiss, "技能详情", buttons = {
            if (skill.canDelete) DButton(stringResource(R.string.delete), { dialog = SkillDialog.Delete }, variant = BtnVariant.Danger, enabled = !working)
            DButton(stringResource(R.string.close), dismiss)
        }) {
            Text(skill.name, style = DshType.base16m, color = Dsh.colors.labelPrimary)
            Text(listOfNotNull(origin, status, if (skill.canDelete) null else stringResource(R.string.preset_read_only))
                .joinToString(" · "), style = DshType.xs13, color = Dsh.colors.labelSecondary)
            skill.path?.takeIf(String::isNotBlank)?.let { Text(it, style = DshType.mono12, color = Dsh.colors.labelSecondary) }
            skillLine(skill)?.let { Text(it, style = DshType.s14) }
            if (skill.editable) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ext_enable), Modifier.weight(1f), style = DshType.s14, color = Dsh.colors.labelPrimary)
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
internal fun InstalledRow(
    title: String,
    @DrawableRes icon: Int,
    summary: String? = null,
    warning: Boolean = false,
    error: String? = null,
    onDetails: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    val colors = Dsh.colors
    SettingsCard {
        Row(Modifier.fillMaxWidth().pressable(onDetails, Radius.md, onClickLabel = "查看详情")
            .heightIn(min = 72.dp).padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            SettingsRowIcon(icon, if (warning) colors.warnLabel else colors.actionInk)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = DshType.base16m, color = colors.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (summary != null) Text(summary, style = DshType.xs13, color = if (warning) colors.warnLabel else colors.labelSecondary)
            }
            trailing()
        }
        if (error != null) Text(error, Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
            style = DshType.xs13, color = colors.error)
    }
}

@Composable
private fun InstalledSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    io.github.jackwener.dsh.core.designsystem.NamedSwitch(label, checked, change = onChange)
}

@Composable
private fun UpdateButton(title: String, onClick: () -> Unit) {
    val label = stringResource(R.string.upd_update)
    DButton(label, onClick, Modifier.semantics { contentDescription = "$label · $title" }, size = BtnSize.Sm)
}
