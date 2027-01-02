package io.github.jackwener.dsh.feature.extensions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.Chevron
import io.github.jackwener.dsh.core.designsystem.CodeCard
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.DotKind
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshMarkdown
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.ExpandBody
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.KeyValue
import io.github.jackwener.dsh.core.designsystem.ChoiceStrip
import io.github.jackwener.dsh.core.designsystem.NamedSwitch
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsGroupTitle
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.StateDot
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.designsystem.copyText
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.engine.RpcJson
import io.github.jackwener.dsh.core.extensions.ExtPlugin
import io.github.jackwener.dsh.core.extensions.ExtStatus
import io.github.jackwener.dsh.core.extensions.ExtText
import io.github.jackwener.dsh.core.extensions.FormField
import io.github.jackwener.dsh.core.extensions.GithubPin
import io.github.jackwener.dsh.core.extensions.MarketEntry
import io.github.jackwener.dsh.core.extensions.MarketIndex
import io.github.jackwener.dsh.core.extensions.MarketInstall
import io.github.jackwener.dsh.core.extensions.SchemaForm
import kotlinx.serialization.json.JsonPrimitive

/** An installed plugin (§9.4): header, actions, README, what it adds, settings form, advanced. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PluginDetailPage(vm: ExtensionsViewModel, name: String, onBack: () -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    val list by vm.store.list.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val errors by vm.actionErrors.collectAsStateWithLifecycle()
    val details by vm.details.collectAsStateWithLifecycle()
    val market by vm.market.state.collectAsStateWithLifecycle()
    val p = list?.plugins?.firstOrNull { it.name == name }
    if (p == null) {
        // Uninstalled from this page (or gone after a restart).
        if (list == null) EngineGate(vm) else LaunchedEffect(name) { onBack() }
        return
    }
    LaunchedEffect(name, market.revision) { if (market.initialized) vm.market.check(name) }
    val entry = market.checked[name] ?: remember(name, market.revision) { vm.market.entry(MarketIndex.DEFAULT_URL, name) }
    val pin = MarketInstall.pin(p)
    val installedEntry = entry?.copy(defaultVersion = p.version)?.takeIf {
        pin != null && p.version != null && MarketInstall.pin(it)?.let { known ->
            pin.sameSource(known) && pin.commit == known.commit
        } == true
    }
    val update = entry?.takeIf { MarketInstall.isUpdate(it, p) }
    val npmUpdate = p.update?.takeIf { MarketInstall.isNpmUpdate(p, it.version) }
    val hasSource = !p.malformed && p.source?.kind in setOf("github", "file", "tarball", "npm")
    LaunchedEffect(name, hasSource) { if (hasSource) vm.loadDetail(name) }
    var confirmRemove by remember(name) { mutableStateOf(false) }
    var confirmNpm by remember(name, p.version, p.source, npmUpdate) { mutableStateOf(false) }

    Spacer(Modifier.height(8.dp))
    SettingsCard {
        SettingsRow(statusLine(p), divider = false,
            leading = { PluginIcon(p.iconDataUrl, statusDot(p)) },
            trailing = { if (name in busy) Spinner(14.dp) else if (p.status != ExtStatus.SUSPENDED) NamedSwitch(p.displayTitle, p.enabled) { vm.setEnabled(name, it) } })
        p.descriptionText?.let { Text(it, Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp), style = DshType.xs13, color = c.labelSecondary) }
        Column(Modifier.padding(horizontal = 16.dp)) {
            KeyValue("包名", p.name, mono = true)
            p.version?.let { KeyValue("已安装版本", it, mono = true) }
            if (pin != null) {
                MarketSourceInfo(pin, installedEntry, list?.dshVersion)
            } else {
                KeyValue("来源", sourceLabel(p.source?.kind) ?: "来源不明，无法自动更新")
                KeyValue("验证状态", "未验证")
            }
            if (update != null) {
                KeyValue("可更新至", update.installVersion?.version.orEmpty(), mono = true)
                update.installVersion?.engines?.get("dsh")?.let { KeyValue("新版要求", "DSH $it") }
            } else if (entry != null && pin != null && entry.installVersion?.version == p.version && installedEntry == null) {
                Text("市场中同版本的来源或提交已变化，请核对仓库。", style = DshType.xs13, color = c.warnLabel)
            }
        }
        // #80/#88: its pages / panels / settings card belong to the web client, which the phone does not have.
        if (p.webUi) SettingsRow(stringResource(R.string.ext_web_ui_title), listOfNotNull(
            stringResource(if (p.webOnly) R.string.ext_web_ui_only else R.string.ext_web_ui_host),
            if (p.rows.any { it.configurable && it.entryId != null }) stringResource(R.string.ext_web_ui_settings) else null,
        ).joinToString("\n"), leading = { StateDot(DotKind.Info) })
        p.suspended?.let { s ->
            SettingsRow(if (s.reason == "crash") stringResource(R.string.ext_suspended_crash, Fmt.relative(context, s.at)) else stringResource(R.string.ext_suspended_safe),
                s.message, leading = { StateDot(DotKind.Warn) },
                trailing = { DButton(stringResource(R.string.ext_resume), { vm.resume(name) }, size = BtnSize.Sm, enabled = name !in busy) })
        }
        if (p.status in setOf(ExtStatus.FAILED, ExtStatus.WAITING, ExtStatus.INCOMPATIBLE)) {
            val waiting = p.rows.flatMap { it.waitingFor }.distinct()
            SettingsRow(p.statusDetail?.let { ExtText.error(context, it) } ?: stringResource(when (p.status) {
                ExtStatus.WAITING -> R.string.ext_status_waiting
                ExtStatus.INCOMPATIBLE -> R.string.ext_status_incompatible
                else -> R.string.ext_status_failed
            }),
                if (waiting.isNotEmpty()) stringResource(R.string.ext_waiting_for, waiting.joinToString(", ")) else null,
                leading = { StateDot(if (p.status == ExtStatus.FAILED) DotKind.Error else DotKind.Warn) })
        }
        FlowRow(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            when {
                update != null -> DButton(stringResource(R.string.upd_update), { vm.install.startMarket(update, p) }, size = BtnSize.Sm, enabled = name !in busy)
                npmUpdate?.compatible == true -> DButton(stringResource(R.string.ext_update_to, npmUpdate.version),
                    { confirmNpm = true }, size = BtnSize.Sm, enabled = name !in busy)
            }
            DButton(stringResource(R.string.ext_uninstall), { confirmRemove = true }, variant = BtnVariant.Danger, size = BtnSize.Sm, enabled = name !in busy)
        }
        errors[name]?.let { Text(ExtText.error(context, it), Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), style = DshType.xxs12, color = c.error) }
    }

    SettingsCard(Modifier.padding(top = 12.dp)) {
        SettingsRow(stringResource(R.string.ext_ask_before_call), stringResource(R.string.ext_ask_before_call_desc), divider = false,
            trailing = { DSwitch(p.askBeforeCall, { vm.setAskBeforeCall(name, it) }) })
    }

    Provides(p)

    // Settings: one form per configurable row (instant save through config-editor).
    val configurable = p.rows.filter { it.configurable && it.entryId != null }
    if (configurable.isNotEmpty()) {
        SettingsGroupTitle(stringResource(R.string.ext_settings))
        configurable.forEach { row ->
            if (configurable.size > 1) Text(row.id, Modifier.padding(start = 4.dp, top = 4.dp, bottom = 4.dp), style = DshType.mono11, color = c.labelSecondary)
            androidx.compose.runtime.key(row.entryId) { ConfigForm(vm, row.entryId!!) }
        }
    }

    // README (dsh's detail: locale meta.detail → README → repository README).
    if (hasSource) {
        val detail = details[name]
        var readme by rememberSaveable(name) { mutableStateOf(false) }
        SettingsCard(Modifier.padding(top = 12.dp)) {
            SettingsRow("README", divider = false, onClick = { readme = !readme }, trailing = { Chevron(open = readme) })
            if (readme) Box(Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                when {
                    detail == null -> Spinner(14.dp)
                    detail.markdown.isNullOrBlank() -> Text(stringResource(R.string.ext_readme_none), style = DshType.xs13, color = c.labelSecondary)
                    else -> DshMarkdown(detail.markdown.take(60_000))
                }
            }
        }
    }

    Advanced(vm, p)

    if (confirmNpm && npmUpdate != null) DDialog({ confirmNpm = false }, "确认更新", buttons = {
        DButton(stringResource(R.string.cancel), { confirmNpm = false }, variant = BtnVariant.Outline)
        DButton("确认更新", { confirmNpm = false; vm.update(name, npmUpdate.version) })
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            KeyValue("来源", "npm · ${p.name}")
            KeyValue("版本", "${p.version} → ${npmUpdate.version}", mono = true)
            Text(stringResource(R.string.ext_trust_notice), style = DshType.xs13, color = c.labelSecondary)
        }
    }

    val feedback = rememberFeedback()
    if (confirmRemove) DDialog({ confirmRemove = false }, stringResource(R.string.ext_uninstall), buttons = {
        DButton(stringResource(R.string.cancel), { confirmRemove = false }, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.ext_uninstall), {
            confirmRemove = false
            vm.remove(name) { ok -> feedback.show(context.getString(if (ok) R.string.module_removed else R.string.magpie_plugin_remove_failed), error = !ok) }
        }, variant = BtnVariant.Danger)
    }) { Text(stringResource(R.string.ext_uninstall_confirm, p.displayTitle), style = DshType.s14, color = c.labelSecondary) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Provides(p: ExtPlugin) {
    val c = Dsh.colors
    if (p.tools.isEmpty() && p.skills.isEmpty() && p.commands.isEmpty() && p.overrides.isEmpty()) return
    SettingsGroupTitle(stringResource(R.string.ext_provides))
    val groups = listOf(
        Triple(R.string.ext_tools, p.tools, Tone.Neutral),
        Triple(R.string.ext_skills, p.skills, Tone.Neutral),
        Triple(R.string.ext_commands, p.commands.map { "/$it" }, Tone.Neutral),
        Triple(R.string.ext_overrides, p.overrides.map { it.label }, Tone.Warn),
    ).filter { it.second.isNotEmpty() }
    SettingsCard {
        groups.forEachIndexed { i, (title, items, tone) ->
            SettingsRow(stringResource(title), null, divider = i > 0, stacked = true) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { items.forEach { Tag(it, tone, mono = tone == Tone.Neutral) } }
            }
        }
    }
    Text(stringResource(R.string.ext_hardline_note), Modifier.padding(start = 4.dp, top = 6.dp), style = DshType.xxs12, color = c.labelSecondary)
}

/** 高级: components (per-row switches), source, size, skipped optional deps, last error, install log. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Advanced(vm: ExtensionsViewModel, p: ExtPlugin) {
    val c = Dsh.colors
    val context = LocalContext.current
    var open by rememberSaveable(p.name) { mutableStateOf(false) }
    val busy by vm.busy.collectAsStateWithLifecycle()
    val log by vm.log.collectAsStateWithLifecycle()
    Row(Modifier.padding(top = 16.dp).fillMaxWidth().pressable({ open = !open }).padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.ext_advanced), Modifier.weight(1f), style = DshType.xs13m, color = c.labelSecondary)
        Chevron(open = open)
    }
    ExpandBody(open) {
        SettingsCard {
            Text(stringResource(R.string.ext_components), Modifier.padding(start = 16.dp, top = 12.dp), style = DshType.xs13m, color = c.labelSecondary)
            p.rows.forEach { r ->
                SettingsRow(r.id, listOfNotNull(r.module.takeIf { it.isNotBlank() }, r.phase, r.error,
                    r.waitingFor.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.ext_waiting_for, it.joinToString(", ")) }).joinToString(" · "),
                    leading = { StateDot(when { r.error != null -> DotKind.Error; r.phase == "active" -> DotKind.Done; r.waitingFor.isNotEmpty() -> DotKind.Warn; else -> DotKind.Idle }) },
                    trailing = { r.entryId?.let { e -> DSwitch(r.isEnabled, { vm.setRowEnabled(p.name, e, it) }, enabled = p.enabled && p.name !in busy) } })
            }
            Column(Modifier.padding(16.dp)) {
                p.source?.let { source ->
                    val original = source.input ?: source.spec
                    if (original.isNotBlank()) KeyValue(stringResource(R.string.ext_source_spec), original, mono = true)
                }
                p.sizeBytes?.let { KeyValue(stringResource(R.string.ext_size), android.text.format.Formatter.formatShortFileSize(context, it)) }
                p.license?.let { KeyValue(stringResource(R.string.ext_card_license), it) }
                p.publisher?.let { KeyValue(stringResource(R.string.ext_card_publisher), it) }
                if (p.skippedOptional.isNotEmpty()) KeyValue(stringResource(R.string.ext_skipped_optional, p.skippedOptional.size), p.skippedOptional.joinToString(", "), mono = true)
            }
            val lastError = p.statusDetail?.detail ?: p.rows.firstNotNullOfOrNull { it.error }
            lastError?.let { Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) { CodeCard(it, label = stringResource(R.string.ext_last_error), maxHeight = 200.dp) } }
            FlowRow(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DButton(stringResource(R.string.ext_copy_diag), {
                    copyText(context, listOfNotNull("plugin: ${p.name}@${p.version}", "status: ${p.status}", p.source?.input ?: p.source?.spec, lastError, log?.text?.takeLast(4000)).joinToString("\n"))
                }, variant = BtnVariant.Ghost, size = BtnSize.Sm)
                DButton(stringResource(R.string.ext_view_log), { if (log == null) vm.loadLog(p.name) else vm.closeLog() }, variant = BtnVariant.Outline, size = BtnSize.Sm)
            }
            log?.let { l -> Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) { CodeCard(l.text.ifBlank { "—" }, label = l.path ?: "log", maxHeight = 320.dp) } }
        }
    }
}

@Composable
internal fun MarketSourceInfo(pin: GithubPin, entry: MarketEntry?, runtime: String?) {
    KeyValue("来源", "GitHub · ${pin.repository.removePrefix("https://github.com/")}")
    pin.path?.let { KeyValue("插件目录", it, mono = true) }
    KeyValue("提交", pin.commit, mono = true)
    KeyValue("验证状态", if (entry != null && MarketDiscovery.isRecommended(entry)) "此版本已验证" else "此版本未验证")
    val conditions = entry?.installVersion?.engines.orEmpty().map { (engine, range) ->
        "${if (engine == "dsh") "DSH" else engine} $range"
    }
    KeyValue("运行条件", conditions.joinToString(" · ").ifEmpty { if (entry == null) "暂无版本要求信息" else "未声明引擎版本要求" })
    runtime?.takeIf { it.isNotBlank() }?.let { KeyValue("当前引擎", "DSH $it") }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MarketEntryPage(vm: ExtensionsViewModel, url: String, name: String, onInstalled: () -> Unit) {
    val c = Dsh.colors
    val market by vm.market.state.collectAsStateWithLifecycle()
    val list by vm.store.list.collectAsStateWithLifecycle()
    val opener = LocalUriHandler.current
    var linkFailed by remember(url, name) { mutableStateOf(false) }
    LaunchedEffect(url, name) { vm.market.open() }
    val installed = list?.plugins?.firstOrNull { it.name == name }
    LaunchedEffect(installed) { if (installed != null) onInstalled() }
    Spacer(Modifier.height(8.dp))
    val raw = remember(url, name, market.revision) { vm.market.entry(url, name) }
    LaunchedEffect(name, market.revision) { if (raw != null) vm.market.check(name) }
    val checked = market.checked[name]
    if (raw == null) {
        SettingsCard {
            if (market.loading || !market.initialized) Box(Modifier.padding(16.dp)) { Spinner(16.dp) }
            else SettingsRow("未找到此扩展", "请刷新 DSH 市场后重试。", divider = false,
                trailing = { DButton("刷新", { vm.market.load(refresh = true) }, size = BtnSize.Sm) })
        }
        return
    }
    val sourceEntry = checked ?: raw
    var chosenVersion by remember(url, name) { mutableStateOf<String?>(null) }
    val picked = chosenVersion?.let { want -> sourceEntry.versions.firstOrNull { it.version == want } }
        ?: MarketInstall.compatibleVersion(sourceEntry) ?: sourceEntry.installVersion
    val entry = picked?.let { MarketInstall.forVersion(sourceEntry, it) } ?: sourceEntry
    val pin = MarketInstall.pin(entry)
    val blocked = MarketInstall.blocked(entry)
    val switchable = sourceEntry.versions.filter { v ->
        val base = pin ?: return@filter false
        MarketInstall.pin(sourceEntry, v)?.sameSource(base) == true
    }
    SettingsCard {
        val category = MarketDiscovery.category(entry)
        SettingsRow(listOfNotNull(category, entry.author, entry.installVersion?.version).filter(String::isNotBlank).joinToString(" · "),
            MarketDiscovery.description(entry).takeIf(String::isNotBlank), divider = false,
            leading = { ExtensionArtwork(extensionIcon(entry.name, category)) })
        Column(Modifier.padding(horizontal = 16.dp)) {
            KeyValue("包名", name, mono = true)
            if (pin != null) MarketSourceInfo(pin, entry, list?.dshVersion)
            val reason = entry.webOnly?.let { stringResource(R.string.ext_market_web_only_detail, it.labels) } ?: blocked?.message
            if (reason != null) Text(reason, Modifier.padding(vertical = 10.dp), style = DshType.xs13, color = c.warnLabel)
            if (linkFailed) Text("无法打开仓库，请检查浏览器。", style = DshType.xs13, color = c.warnLabel)
        }
        if (switchable.size > 1) Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            var open by remember { mutableStateOf(false) }
            DButton(entry.installVersion?.version.orEmpty() + " ▾", { open = true }, variant = BtnVariant.Outline, size = BtnSize.Sm)
            io.github.jackwener.dsh.core.designsystem.DMenu(open, { open = false }) {
                switchable.forEach { v ->
                    val incompatible = v.compatibility?.compatible == false
                    io.github.jackwener.dsh.core.designsystem.MenuItem(v.version, { open = false; chosenVersion = v.version },
                        description = if (incompatible) stringResource(R.string.ext_status_incompatible) else null,
                        enabled = !incompatible, selected = v.version == entry.installVersion?.version)
                }
            }
        }
        if (pin != null) FlowRow(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            DButton("查看仓库", { linkFailed = runCatching { opener.openUri(pin.treeUrl) }.isFailure }, variant = BtnVariant.Outline, size = BtnSize.Sm)
            if (blocked == null && installed == null) DButton(stringResource(R.string.ext_install), { vm.install.startMarket(entry) }, size = BtnSize.Sm)
            else if (installed == null) CopyMarketButton(entry, list?.dshVersion)
        }
    }
}

// ---- settings form (§7.2) -------------------------------------------------------------------------

@Composable
private fun ConfigForm(vm: ExtensionsViewModel, entryId: String) {
    val c = Dsh.colors
    val editor = remember(entryId) { vm.configEditor(entryId) }
    val s by editor.state.collectAsStateWithLifecycle()
    SettingsCard {
        if (!s.loading && s.loadError == null && s.inferred) Text(stringResource(R.string.ext_settings_inferred), Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
            style = DshType.xxs12, color = c.labelSecondary)
        when {
            s.loading -> Box(Modifier.padding(16.dp)) { Spinner(14.dp) }
            s.loadError != null -> SettingsRow(ExtText.error(LocalContext.current, s.loadError!!), divider = false,
                titleColor = c.error, trailing = { DButton(stringResource(R.string.retry), { editor.load() }, size = BtnSize.Sm) })
            s.fields.isEmpty() -> SettingsRow(stringResource(R.string.ext_settings_none), divider = false)
            else -> s.fields.forEachIndexed { i, f -> FieldView(editor, s, f, divider = i > 0) }
        }
        if (s.saving || s.errors[""] != null) Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (s.saving) { Spinner(12.dp); Spacer(Modifier.width(6.dp)) }
            Text(s.errors[""] ?: stringResource(R.string.ext_settings_saving), style = DshType.xxs12,
                color = if (s.errors[""] != null) c.error else c.labelSecondary)
        }
    }
}

@Composable
private fun FieldView(editor: ConfigEditor, s: ConfigEditor.State, f: FormField, divider: Boolean) {
    val c = Dsh.colors
    val key = f.path.joinToString(".")
    val error = s.errors[key]
    val desc = listOfNotNull(f.description, if (f.locked) stringResource(R.string.ext_setting_locked) else null, error).joinToString("\n").ifEmpty { null }
    val enabled = !f.locked
    when (f) {
        is FormField.Toggle -> SettingsRow(f.title, desc, divider = divider, titleColor = if (error != null) c.error else c.labelPrimary,
            trailing = { DSwitch(SchemaForm.boolOf(s.value, f), { editor.set(f.path, JsonPrimitive(it)) }, enabled = enabled) })
        is FormField.Text -> SettingsRow(f.title, desc, divider = divider, stacked = true) {
            val options = f.options
            if (options != null && options.size <= 4) {
                val cur = SchemaForm.textOf(s.value, f.path).ifEmpty { f.default.orEmpty() }
                ChoiceStrip(options, options.indexOf(cur), Modifier.fillMaxWidth(), enabled = { enabled }) { i ->
                    if (options[i] != cur) editor.set(f.path, JsonPrimitive(options[i]))
                }
            } else if (options != null) {
                var open by remember { mutableStateOf(false) }
                val cur = SchemaForm.textOf(s.value, f.path).ifEmpty { f.default.orEmpty() }
                Box {
                    DButton(cur.ifEmpty { "—" }, { open = true }, variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = enabled)
                    io.github.jackwener.dsh.core.designsystem.DMenu(open, { open = false }) {
                        options.forEach { o -> io.github.jackwener.dsh.core.designsystem.MenuItem(o, { open = false; editor.set(f.path, JsonPrimitive(o)) }, selected = o == cur) }
                    }
                }
            } else {
                var text by remember(key, s.revision) { mutableStateOf(SchemaForm.textOf(s.value, f.path)) }
                if (enabled) DInput(text, { text = it; editor.set(f.path, it.takeIf { v -> v.isNotEmpty() }?.let(::JsonPrimitive)) },
                    placeholder = f.default?.let { if (f.secret) "" else it }.orEmpty(), secret = f.secret, singleLine = !f.multiline,
                    minHeight = if (f.multiline) 80.dp else 40.dp)
                else Text(text.ifEmpty { f.default ?: "—" }.let { if (f.secret && it.isNotEmpty()) "••••••" else it }, style = DshType.s14, color = c.labelSecondary)
                if (f.secret) Text(stringResource(R.string.ext_setting_secret_note), Modifier.padding(top = 4.dp), style = DshType.xxs12, color = c.labelSecondary)
            }
        }
        is FormField.Number -> SettingsRow(f.title, desc, divider = divider, stacked = true) {
            var text by remember(key, s.revision) { mutableStateOf(SchemaForm.numberText(s.value, f.path)) }
            val invalid = stringResource(R.string.ext_number_invalid)
            if (enabled) DInput(text, { t ->
                text = t
                SchemaForm.parseNumber(t, f).onSuccess { editor.set(f.path, it) }.onFailure { editor.invalid(f.path, invalid) }
            }, placeholder = f.default?.let { d -> if (d % 1.0 == 0.0) d.toLong().toString() else d.toString() }.orEmpty(),
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
            else Text(text.ifEmpty { "—" }, style = DshType.s14, color = c.labelSecondary)
            if (f.min != null && f.max != null) Text(stringResource(R.string.ext_number_range, fmt(f.min), fmt(f.max)), Modifier.padding(top = 4.dp), style = DshType.xxs12, color = c.labelSecondary)
        }
        is FormField.StringList -> SettingsRow(f.title, desc, divider = divider, stacked = true) {
            var text by remember(key, s.revision) { mutableStateOf(SchemaForm.listText(s.value, f.path)) }
            if (enabled) DInput(text, { text = it; editor.set(f.path, SchemaForm.parseList(it)) }, placeholder = f.default?.joinToString("\n") ?: stringResource(R.string.ext_setting_list_hint),
                singleLine = false, minHeight = 72.dp)
            else Text(text.ifEmpty { "—" }, style = DshType.s14, color = c.labelSecondary)
        }
        is FormField.Group -> {
            var open by rememberSaveable(key) { mutableStateOf(!f.collapsed) }
            SettingsRow(f.title, f.description, divider = divider, onClick = { open = !open }, trailing = { Chevron(open = open) })
            ExpandBody(open) { Column(Modifier.padding(start = 12.dp)) { f.fields.forEachIndexed { i, sub -> FieldView(editor, s, sub, divider = true) } } }
        }
        is FormField.Raw -> RawField(editor, s, f, if (s.inferred && f.path.isEmpty()) stringResource(R.string.ext_setting_raw_all) else desc, divider)
    }
}

/** 高级：以代码编辑 — one field as JSON (valid YAML), applied on 应用. */
@Composable
private fun RawField(editor: ConfigEditor, s: ConfigEditor.State, f: FormField.Raw, desc: String?, divider: Boolean) {
    val c = Dsh.colors
    var open by remember { mutableStateOf(false) }
    val current = SchemaForm.valueAt(s.value, f.path)
    var text by remember(f.path) { mutableStateOf("") }
    var bad by remember { mutableStateOf(false) }
    // Read when opened: other fields may have changed the value meanwhile.
    LaunchedEffect(open) { if (open) text = current?.let { RpcJson.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), it) }.orEmpty() }
    val title = f.title.ifEmpty { stringResource(R.string.ext_setting_raw) }
    SettingsRow(title, (desc ?: stringResource(R.string.ext_setting_raw)).takeUnless { it == title }, divider = divider, onClick = { open = !open },
        trailing = { Chevron(open = open) })
    ExpandBody(open) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            DInput(text, { text = it; bad = false }, placeholder = f.default?.toString() ?: "{}", singleLine = false, minHeight = 96.dp,
                enabled = !f.locked, isError = bad)
            if (bad) Text(stringResource(R.string.ext_setting_raw_invalid), style = DshType.xxs12, color = c.error)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                DButton(stringResource(R.string.apply), {
                    if (text.isBlank()) editor.set(f.path, null)
                    else runCatching { RpcJson.parseToJsonElement(text) }.onSuccess { editor.set(f.path, it) }.onFailure { bad = true }
                }, size = BtnSize.Sm, enabled = !f.locked)
            }
        }
    }
}

private fun fmt(d: Double) = if (d % 1.0 == 0.0) d.toLong().toString() else d.toString()
