package io.github.jackwener.dsh.feature.extensions

import androidx.compose.runtime.getValue
import io.github.jackwener.dsh.core.designsystem.BoundedBottomSheet
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.CodeCard
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.KeyValue
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.ShimmerText
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.copyText
import io.github.jackwener.dsh.core.extensions.ExtProgress
import io.github.jackwener.dsh.core.extensions.ExtText
import io.github.jackwener.dsh.core.extensions.InspectResult
import io.github.jackwener.dsh.core.extensions.InstallFlow
import io.github.jackwener.dsh.core.extensions.InstallInput
import io.github.jackwener.dsh.core.extensions.SourceKind
import io.github.jackwener.dsh.core.extensions.UserError

/**
 * The one confirmation of an install (§8.1, §9.3): checking → card (source, publisher, downloads,
 * provenance, size, the built-in settings it changes, the honest trust notice) → progress → result.
 * There is no other dialog: an incompatible version offers 仍要安装 as a link on the same card.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InstallSheet(vm: ExtensionsViewModel) {
    val state by vm.install.state.collectAsStateWithLifecycle()
    if (state == InstallFlow.State.Idle) return
    val c = Dsh.colors
    // Closing progress never cancels the job. Its result automatically opens a fresh sheet.
    val request = (state as? InstallFlow.State.Installing)?.requestId
    val hidden = androidx.compose.runtime.saveable.rememberSaveable(request) { androidx.compose.runtime.mutableStateOf(false) }
    if (request != null && hidden.value) {
        androidx.compose.ui.window.Popup(alignment = Alignment.BottomCenter) {
            val progress by vm.store.progress.collectAsStateWithLifecycle()
            DButton(phaseText(progress[request]), { hidden.value = false }, Modifier.navigationBarsPadding().padding(12.dp))
        }
        return
    }
    val displayed = state
    BoundedBottomSheet({
        if (request != null) hidden.value = true else if (vm.install.state.value === displayed) vm.install.dismiss()
    }, containerColor = c.bgLayer2,
        shape = Radius.panel.copy(bottomStart = androidx.compose.foundation.shape.CornerSize(0.dp), bottomEnd = androidx.compose.foundation.shape.CornerSize(0.dp)),
        scrimColor = c.scrim) {
        Column(Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.85f).dp).verticalScroll(rememberScrollState())
            .navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (val s = state) {
                is InstallFlow.State.Inspecting -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Spinner(16.dp); Spacer(Modifier.width(10.dp))
                    Column {
                        Text(s.input.marketEntry?.let(MarketDiscovery::title) ?: s.input.spec, style = DshType.s14m, color = c.labelPrimary, maxLines = 2)
                        ShimmerText(stringResource(R.string.ext_inspecting), DshType.xs13, c.labelSecondary, true)
                    }
                }
                is InstallFlow.State.Confirm -> ConfirmCard(vm, s.input, s.info, error = null)
                is InstallFlow.State.Installing -> {
                    Header(s.info?.titleText ?: s.info?.name ?: s.input.spec, s.info?.version, s.input)
                    val progress by vm.store.progress.collectAsStateWithLifecycle()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Spinner(14.dp); Spacer(Modifier.width(8.dp))
                        ShimmerText(phaseText(progress[s.requestId]), DshType.xs13, c.labelSecondary, true)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        DButton(stringResource(R.string.cancel), { vm.install.cancel() }, variant = BtnVariant.Outline, size = BtnSize.Sm)
                    }
                }
                is InstallFlow.State.Done -> {
                    val version = s.view.version ?: s.info?.version
                    val title = s.info?.titleText ?: s.info?.name.orEmpty()
                    val result = if (s.previousVersion != null) {
                        listOfNotNull(s.previousVersion, version).joinToString(" → ")
                    } else version
                    val status = if (s.previousVersion == null) stringResource(R.string.ext_installed_done, title)
                        else stringResource(R.string.module_updated) + " · " + title
                    Header(status, result)
                    if (s.view.restartRequired || s.view.application == "restart-required") {
                        Text(stringResource(R.string.ext_installed_restart), style = DshType.xs13, color = c.labelSecondary)
                    }
                    s.view.warnings.forEach { Text(it, style = DshType.xxs12, color = c.warnLabel) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        DButton(stringResource(R.string.close), { vm.install.dismiss() }, size = BtnSize.Sm)
                    }
                }
                is InstallFlow.State.Failed -> if (s.canForce && s.info != null) ConfirmCard(vm, s.input, s.info, s.error)
                    else FailedCard(vm, s)
                InstallFlow.State.Idle -> {}
            }
        }
    }
}

@Composable
private fun Header(title: String, version: String?, input: InstallInput? = null) {
    val c = Dsh.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        val entry = input?.marketEntry
        if (entry != null) DIcon(extensionIcon(MarketDiscovery.category(entry)), size = 24.dp, tint = c.actionInk)
        else PluginIcon(null, null)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = DshType.base16m, color = c.labelPrimary)
            version?.let { Text(it, style = DshType.mono12, color = c.labelSecondary) }
        }
    }
}

@Composable
private fun phaseText(p: ExtProgress?): String = when (p?.phase) {
    "resolving" -> if (p.index != null && p.total != null && p.total > 1) stringResource(R.string.ext_phase_resolving_n, p.index, p.total) else stringResource(R.string.ext_phase_resolving)
    "installing" -> stringResource(R.string.ext_phase_installing)
    "checking" -> stringResource(R.string.ext_phase_checking)
    "applying" -> stringResource(R.string.ext_phase_applying)
    else -> stringResource(R.string.ext_phase_resolving)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConfirmCard(vm: ExtensionsViewModel, input: InstallInput, info: InspectResult, error: UserError?) {
    val c = Dsh.colors
    val context = LocalContext.current
    val list by vm.store.list.collectAsStateWithLifecycle()
    val entry = input.marketEntry
    val previous = input.previousVersion
    val pin = input.pin
    val action = if (previous != null) "确认更新" else if (pin != null) "确认安装" else stringResource(R.string.ext_install)
    Header(entry?.let(MarketDiscovery::title) ?: info.titleText ?: info.name, if (pin == null) info.version else null, input)
    (entry?.let(MarketDiscovery::description)?.ifBlank { null } ?: info.descriptionText)?.let {
        Text(it, style = DshType.xs13, color = c.labelSecondary, maxLines = 4)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (pin != null) {
            KeyValue("包名", info.name, mono = true)
            KeyValue("版本", listOfNotNull(previous, info.version).joinToString(" → "), mono = true)
            MarketSourceInfo(pin, entry, list?.dshVersion)
        } else {
            val source = listOfNotNull(sourceLabel(info.kind) ?: info.kind, info.repo ?: info.registry?.removePrefix("https://")?.trimEnd('/')).joinToString(" · ")
            if (source.isNotBlank()) KeyValue(stringResource(R.string.ext_card_source), source)
            KeyValue("包名", info.name, mono = true)
            KeyValue("安装来源", input.spec, mono = true)
        }
        (info.publisher ?: info.maintainers.firstOrNull())?.let { KeyValue(stringResource(R.string.ext_card_publisher), (listOf(it) + info.maintainers.filter { m -> m != it }.take(2)).joinToString(", ")) }
        info.downloads?.let { KeyValue(stringResource(R.string.ext_card_downloads), "%,d".format(it)) }
        info.license?.let { KeyValue(stringResource(R.string.ext_card_license), it) }
        info.publishedAt?.let { KeyValue(stringResource(R.string.ext_card_published), Fmt.relative(context, if (it < 100_000_000_000L) it * 1000 else it)) }
        info.sizeBytes?.let { KeyValue(stringResource(R.string.ext_card_size), android.text.format.Formatter.formatShortFileSize(context, it)) }
    }
    if (pin == null && info.provenance == true) Row(verticalAlignment = Alignment.CenterVertically) {
        DIcon(R.drawable.dsw_check_circle_outline, size = 14.dp, tint = c.positiveInk); Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.ext_card_provenance), style = DshType.xs13, color = c.labelSecondary)
    }
    if (info.overrides.isNotEmpty()) Text(stringResource(R.string.ext_card_changes, info.overrides.joinToString("、") { it.label }), style = DshType.xs13m, color = c.warnLabel)
    if (previous != null) Text("更新将保留原有配置和启停状态。", style = DshType.xs13, color = c.labelSecondary)
    // The trust notice is the card body, not an extra dialog (§8.1).
    Text(stringResource(R.string.ext_trust_notice), style = DshType.xs13, color = c.labelSecondary)
    val incompatible = error?.code == "incompatible-version" || !info.compatible
    if (incompatible) {
        Text(error?.let { ExtText.error(context, it) }
            ?: stringResource(R.string.ext_incompatible, info.titleText ?: info.name, info.requiredRange ?: "?", list?.dshVersion?.ifBlank { null } ?: "?"),
            style = DshType.xs13, color = c.warnLabel)
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DButton(stringResource(R.string.cancel), { vm.install.dismiss() }, variant = BtnVariant.Outline, size = BtnSize.Md)
        if (!incompatible) DButton(action, { vm.install.confirm() }, size = BtnSize.Md)
    }
    if (incompatible && pin == null) DButton(stringResource(R.string.ext_force_install), { vm.install.confirm(force = true) }, Modifier.fillMaxWidth(), variant = BtnVariant.Ghost, size = BtnSize.Sm)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FailedCard(vm: ExtensionsViewModel, s: InstallFlow.State.Failed) {
    val c = Dsh.colors
    val context = LocalContext.current
    val log by vm.log.collectAsStateWithLifecycle()
    Header(s.input.marketEntry?.let(MarketDiscovery::title) ?: s.info?.titleText ?: s.info?.name?.ifBlank { null } ?: s.input.spec.take(80),
        s.input.version ?: s.info?.version, s.input)
    Text(ExtText.error(context, s.error), style = DshType.s14, color = c.error)
    s.error.detail?.takeIf { it.isNotBlank() }?.let { CodeCard(it, maxHeight = 160.dp) }
    log?.let { l -> CodeCard(l.text.ifBlank { "—" }, label = l.path ?: "log", maxHeight = 240.dp) }
    val actions = s.error.actions
    val networkish = s.error.code in setOf("network", "integrity", "not-found") || UserError.RETRY_MIRROR in actions
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (UserError.OPEN_LOG in actions || s.error.code == "pnpm-failed" || s.error.logPath != null)
            DButton(stringResource(R.string.ext_view_log_btn), { if (log == null) vm.loadLog(s.info?.name) else vm.closeLog() }, variant = BtnVariant.Ghost, size = BtnSize.Sm)
        DButton(stringResource(R.string.ext_copy_diag), {
            copyText(context, listOfNotNull("input: ${s.input.spec}", "code: ${s.error.code}", s.error.message, s.error.detail, log?.text?.takeLast(4000)).joinToString("\n"))
        }, variant = BtnVariant.Ghost, size = BtnSize.Sm)
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DButton(stringResource(R.string.close), { vm.closeLog(); vm.install.dismiss() }, variant = BtnVariant.Outline, size = BtnSize.Sm)
        if (networkish && s.input.kind == SourceKind.Npm) DButton(stringResource(R.string.ext_retry_mirror), { vm.closeLog(); vm.retryOtherRegistry(s.input.spec) }, size = BtnSize.Sm)
        else if (s.input.installable && s.error.code !in setOf("needs-web-services", "native-addon", "prebuilt-binary", "needs-desktop-browser", "not-bundle", "needs-git", "needs-build", "already-installed", "market-engine-required", "incompatible-version"))
            DButton(stringResource(R.string.retry), { vm.closeLog(); vm.install.retry() }, size = BtnSize.Sm)
    }
    Spacer(Modifier.height(4.dp))
}
