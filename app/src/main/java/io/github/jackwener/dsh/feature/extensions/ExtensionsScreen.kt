package io.github.jackwener.dsh.feature.extensions

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DotKind
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.StateDot
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.engine.EngineState
import io.github.jackwener.dsh.core.extensions.ExtCodes
import io.github.jackwener.dsh.core.extensions.ExtPlugin
import io.github.jackwener.dsh.core.extensions.ExtStatus
import io.github.jackwener.dsh.core.extensions.ExtText
import io.github.jackwener.dsh.core.extensions.RestartState
import io.github.jackwener.dsh.nav.IndexesRoute
import io.github.jackwener.dsh.nav.MarketEntryRoute
import io.github.jackwener.dsh.nav.PluginRoute
import io.github.jackwener.dsh.nav.Route

/** The settings graph owns one model so detail pages and share intents share installation state. */
@Composable
internal fun language(): String = LocalConfiguration.current.locales[0].toLanguageTag()

/** The 扩展 section page (the tabs). [onTop]: this page is the current one (the install sheet shows on one page only). */
@Composable
fun ExtensionsSection(open: (Route) -> Unit, onTop: Boolean = true, vm: ExtensionsViewModel = hiltViewModel()) {
    LaunchedEffect(vm) { vm.openOnce() }
    // Shared to DSH (分享 → 安装为 DSH 扩展): start the matching flow once (the share opened this page).
    val shared by vm.repo.pendingInput.collectAsStateWithLifecycle()
    LaunchedEffect(shared) {
        val input = shared ?: return@LaunchedEffect
        vm.repo.pendingInput.value = null
        when (io.github.jackwener.dsh.core.extensions.ShareTarget.of(input)) {
            io.github.jackwener.dsh.core.extensions.ShareTarget.Plugin -> { vm.tab.value = 0; vm.install.start(input) }
            io.github.jackwener.dsh.core.extensions.ShareTarget.Skill -> { vm.tab.value = 1; vm.skills.preview(input) }
        }
    }
    ExtensionBrowser(vm, open)
    if (onTop) { InstallSheet(vm); SkillImportDialog(vm) }
}

/** The top bar title of an extensions sub-page. */
@Composable
fun extensionsPageTitle(route: Route, vm: ExtensionsViewModel = hiltViewModel()): String {
    val list by vm.store.list.collectAsStateWithLifecycle()
    val market by vm.market.state.collectAsStateWithLifecycle()
    return when (route) {
        is PluginRoute -> list?.plugins?.firstOrNull { it.name == route.name }?.displayTitle ?: route.name
        is MarketEntryRoute -> remember(route, market.revision) { vm.market.entry(route.url, route.name)?.let(MarketDiscovery::title) ?: route.name }
        IndexesRoute -> "DSH 市场"
        else -> stringResource(R.string.set_extensions)
    }
}

/**
 * An extensions sub-page's content. [onBack] is up one level (done / uninstalled / installed);
 */
@Composable
fun ExtensionsSubPage(route: Route, onBack: () -> Unit, onTop: Boolean, vm: ExtensionsViewModel = hiltViewModel()) {
    LaunchedEffect(vm) { vm.openOnce() }
    when (route) {
        is PluginRoute -> PluginDetailPage(vm, route.name, onBack = onBack)
        is MarketEntryRoute -> MarketEntryPage(vm, route.url, route.name, onInstalled = onBack)
        else -> {}
    }
    if (onTop) InstallSheet(vm)
}

/** Engine starting / failed (§9.2: 引擎未运行 → 启动 / 安全模式启动). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EngineGate(vm: ExtensionsViewModel) {
    val c = Dsh.colors
    val engine by vm.engineState.collectAsStateWithLifecycle()
    val loading by vm.store.loading.collectAsStateWithLifecycle()
    val error = vm.store.loadError.collectAsStateWithLifecycle().value
    val context = LocalContext.current
    when {
        // Only a dead / unreachable engine is 引擎没能启动; an answer the app could not read is not (the engine runs).
        !loading && (engine is EngineState.Failed || error?.code == ExtCodes.ENGINE_UNAVAILABLE) -> SettingsCard(Modifier.padding(top = 12.dp)) {
            SettingsRow(stringResource(R.string.ext_engine_failed), divider = false, leading = { StateDot(DotKind.Error) })
            val message = (engine as? EngineState.Failed)?.message?.takeIf(String::isNotBlank) ?: error?.let { ExtText.error(context, it) }
            if (message != null) Text(message, Modifier.padding(horizontal = 18.dp).heightIn(max = 96.dp)
                .verticalScroll(rememberScrollState()), style = DshType.xs13, color = c.error)
            SettingsRow(stringResource(R.string.ext_safe_mode_start), stringResource(R.string.ext_safe_mode_start_desc), stacked = true) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DButton(stringResource(R.string.ext_engine_retry), { vm.retry() }, size = BtnSize.Sm)
                    DButton(stringResource(R.string.ext_safe_mode_start), { vm.startSafeMode() }, variant = BtnVariant.Outline, size = BtnSize.Sm)
                }
            }
        }
        !loading && error != null -> SettingsCard(Modifier.padding(top = 12.dp)) {
            SettingsRow(stringResource(R.string.ext_list_failed), ExtText.error(context, error), divider = false, leading = { StateDot(DotKind.Warn) },
                trailing = { DButton(stringResource(R.string.retry), { vm.retry() }, variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !loading) })
        }
        loading -> Row(Modifier.padding(top = 12.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Spinner(14.dp); Spacer(Modifier.width(8.dp))
            Text(stringResource(if (engine == EngineState.Ready) R.string.ext_list_loading else R.string.ext_engine_starting),
                style = DshType.xs13, color = c.labelSecondary)
        }
    }
}

/** Safe mode, and changes waiting for the engine to be idle (§7.4, §7.6). */
@Composable
internal fun StatusBanners(vm: ExtensionsViewModel) {
    val list by vm.store.list.collectAsStateWithLifecycle()
    val restart by vm.store.restart.collectAsStateWithLifecycle()
    list?.takeIf { it.showSafeModeBanner }?.let { l ->
        val res = when (l.safeModeReason) {
            "requested" -> R.string.ext_safe_mode_banner_requested
            "crash-loop" -> R.string.ext_safe_mode_banner_crash_loop
            else -> R.string.ext_safe_mode_banner
        }
        Notice(stringResource(res, l.safeModePaused), Tone.Warn)
    }
    when (restart) {
        RestartState.WaitingForIdle -> Notice(stringResource(R.string.ext_restart_pending), Tone.Info) {
            DButton(stringResource(R.string.ext_restart_now), { vm.restartNow() }, size = BtnSize.Sm, variant = BtnVariant.Outline)
        }
        RestartState.Restarting -> Notice(stringResource(R.string.ext_restarting), Tone.Info, busy = true)
        RestartState.Idle -> {}
    }
}

/** 引擎常驻 is off but a plugin works in the background (a heartbeat, a bot): suggest it (#52). */
@Composable
internal fun KeepAliveHint(vm: ExtensionsViewModel) {
    val list by vm.store.list.collectAsStateWithLifecycle()
    val s by vm.settings.collectAsStateWithLifecycle()
    if (!io.github.jackwener.dsh.core.engine.EngineKeepAlive.suggest(s.engineKeepAlive, s.pluginBackgroundSeen, list?.plugins.orEmpty())) return
    Notice(stringResource(R.string.engine_keep_alive_hint), Tone.Info) {
        DButton(stringResource(R.string.engine_keep_alive_enable), { vm.enableEngineKeepAlive() }, size = BtnSize.Sm, variant = BtnVariant.Outline)
    }
}

/** An in-page notice (not a dialog): tinted card with optional action. */
@Composable
internal fun Notice(text: String, tone: Tone, busy: Boolean = false, action: (@Composable () -> Unit)? = null) {
    val c = Dsh.colors
    val bg = when (tone) { Tone.Warn -> c.warnTertiary; Tone.Error -> c.hoverDanger; Tone.Success -> c.successTertiary; else -> c.businessTertiary }
    Row(Modifier.padding(top = 12.dp).fillMaxWidth().clip(Radius.lg).background(bg).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (busy) Spinner(14.dp)
        Text(text, Modifier.weight(1f), style = DshType.xs13, color = c.labelPrimary)
        action?.invoke()
    }
}

internal fun statusDot(p: ExtPlugin) = when (p.status) {
    ExtStatus.ACTIVE -> DotKind.Done
    ExtStatus.FAILED -> DotKind.Error
    ExtStatus.WAITING, ExtStatus.INCOMPATIBLE, ExtStatus.SUSPENDED -> DotKind.Warn
    ExtStatus.RESTART_PENDING -> DotKind.Info
    else -> DotKind.Idle
}

/** "npm · 运行中 · 2 个工具" (§9.2). */
@Composable
internal fun statusLine(p: ExtPlugin): String {
    val parts = mutableListOf<String>()
    if (p.malformed) return stringResource(R.string.err_bad_entry_short)
    sourceLabel(p.source?.kind)?.let { parts += it }
    parts += when (p.status) {
        ExtStatus.ACTIVE -> listOfNotNull(stringResource(R.string.ext_status_active),
            p.tools.size.takeIf { it > 0 }?.let { stringResource(R.string.ext_count_tools, it) },
            p.skills.size.takeIf { it > 0 }?.let { stringResource(R.string.ext_count_skills, it) },
            p.commands.size.takeIf { it > 0 }?.let { stringResource(R.string.ext_count_commands, it) }).joinToString(" · ")
        ExtStatus.RESTART_PENDING -> stringResource(R.string.ext_status_pending)
        ExtStatus.INCOMPATIBLE -> stringResource(R.string.ext_status_incompatible)
        ExtStatus.FAILED -> stringResource(R.string.ext_status_failed)
        ExtStatus.WAITING -> stringResource(R.string.ext_status_waiting)
        ExtStatus.SUSPENDED -> stringResource(R.string.ext_status_suspended)
        else -> stringResource(R.string.ext_status_disabled)
    }
    if (p.webUi) parts += stringResource(if (p.webOnly) R.string.ext_status_web_only else R.string.ext_status_web_ui)
    if (p.update != null && !p.update.compatible) parts += updateBlocked(p.update)
    return parts.joinToString(" · ")
}

/** Why a newer version cannot be installed (#79): the engine range it asks for, when known. */
@Composable
internal fun updateBlocked(u: io.github.jackwener.dsh.core.extensions.ExtUpdate): String =
    u.range?.let { stringResource(R.string.ext_update_needs_engine, u.version, it) } ?: stringResource(R.string.ext_update_needs_app, u.version)

@Composable
internal fun sourceLabel(kind: String?): String? = when (kind) {
    "npm" -> stringResource(R.string.ext_source_npm)
    "github" -> stringResource(R.string.ext_source_github)
    "file" -> stringResource(R.string.ext_source_file)
    "tarball" -> stringResource(R.string.ext_source_tarball)
    else -> null
}

/**
 * 32 dp icon with the status dot on its corner. Only inline `data:` icons are drawn (the app has no
 * network image loader, and URL icons would disclose the user's IP to the image host); others get the plugin glyph.
 */
@Composable
internal fun PluginIcon(icon: String?, dot: DotKind?) {
    val c = Dsh.colors
    Box(Modifier.size(32.dp)) {
        if (icon != null && icon.startsWith("data:image/")) {
            AsyncImage(icon, null, Modifier.size(24.dp).align(Alignment.Center))
        } else DIcon(R.drawable.dsw_cordis_plugin_outline, Modifier.align(Alignment.Center), size = 24.dp, tint = c.actionInk)
        if (dot != null) Box(Modifier.align(Alignment.BottomEnd)) { StateDot(dot, 7.dp) }
    }
}

@Composable
internal fun LinkDialog(onDismiss: () -> Unit, onSubmit: (String) -> Unit, title: String = stringResource(R.string.ext_add_menu_link), hint: String = stringResource(R.string.ext_link_hint)) {
    var text by remember { mutableStateOf("") }
    DDialog(onDismiss, title, buttons = {
        DButton(stringResource(R.string.cancel), onDismiss, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.ext_continue), { onSubmit(text.trim()) }, enabled = text.isNotBlank())
    }) {
        DInput(text, { text = it }, placeholder = hint, singleLine = false, minHeight = 64.dp)
    }
}
