package io.github.jackwener.dsh.feature.settings

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import ui.feice.mochi.effect.elastic.mochiPressDeform
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.engine.EngineState
import io.github.jackwener.dsh.core.engine.LinuxExtension
import io.github.jackwener.dsh.core.engine.LinuxRuntimeInstaller
import io.github.jackwener.dsh.core.engine.ProgrammingKit
import io.github.jackwener.dsh.core.remote.RemoteState
import io.github.jackwener.dsh.feature.conversation.HomeViewModel
import io.github.jackwener.dsh.feature.conversation.rememberHomeMotion
import io.github.jackwener.dsh.feature.runtime.LinuxSetupViewModel
import io.github.jackwener.dsh.nav.Route
import io.github.jackwener.dsh.nav.SectionRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val LocalOverview = staticCompositionLocalOf { false }
internal val LocalMotion = staticCompositionLocalOf { false }
private val card = RoundedCornerShape(18.dp)
private val ease = CubicBezierEasing(.2f, .85f, .3f, 1f)

@Composable
internal fun HeaderSearch(open: Boolean, query: String, hint: Int, motion: Boolean, close: () -> Unit, change: (String) -> Unit) {
    val requester = remember { FocusRequester() }
    AnimatedVisibility(open,
        enter = expandHorizontally(tween(if (motion) 310 else 0, easing = ease), expandFrom = Alignment.End) + fadeIn(tween(if (motion) 180 else 0)),
        exit = shrinkHorizontally(tween(if (motion) 150 else 0), shrinkTowards = Alignment.End) + fadeOut(tween(if (motion) 120 else 0))) {
        SettingsSearch(query, Modifier.focusRequester(requester), close, hint, change)
        LaunchedEffect(open) { if (open) requester.requestFocus() }
    }
}

@Composable
internal fun SettingsOverview(back: () -> Unit, content: @Composable (String) -> Unit) {
    val c = if (Dsh.colors.isDark) Dsh.colors else SettingsDsh
    val motion = rememberHomeMotion()
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val scroll = rememberScrollState()
    val results = rememberScrollState()
    val focus = LocalFocusManager.current
    fun close() { focus.clearFocus(); searching = false; query = "" }
    BackHandler(searching) { close() }
    LaunchedEffect(query) { if (query.isNotBlank()) results.scrollTo(0) }
    CompositionLocalProvider(LocalOverview provides true, LocalMotion provides motion, LocalSugarSettings provides true,
        LocalDshColors provides c) {
        MaterialTheme(colorScheme = schemeOf(c)) {
            val collapse = with(LocalDensity.current) { 52.dp.toPx() }
            val compact by remember(collapse) { derivedStateOf { scroll.value >= collapse } }
            val overscroll = rememberMochiOverscrollEffect()
            Column(Modifier.fillMaxSize().background(c.bgBase)
                .statusBarsPadding().imePadding().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                val surface by animateFloatAsState(if (compact || searching) 1f else 0f,
                    tween(if (motion) 170 else 0), label = "overviewBar")
                Row(Modifier.widthIn(max = 640.dp).fillMaxWidth()
                    .heightIn(min = 60.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    OverviewButton(R.drawable.dsw_chevron_left_outline, R.string.back) { if (searching) close() else back() }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        if (!searching) {
                            if (compact) Text(stringResource(R.string.settings), Modifier.fillMaxWidth().padding(end = 48.dp)
                                .graphicsLayer { alpha = surface }, color = c.labelPrimary, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                style = DshType.base16m, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            OverviewButton(R.drawable.sugar_line_search, R.string.settings_search_hint) { searching = true }
                        }
                        HeaderSearch(searching, query, R.string.settings_search_hint, motion, ::close) { query = it.take(160) }
                    }
                }
                Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().weight(1f)
                    .verticalScroll(if (query.isBlank()) scroll else results, overscrollEffect = if (motion) overscroll else null)
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp)) {
                    if (query.isBlank()) Text(stringResource(R.string.settings), Modifier.padding(start = 4.dp, bottom = 14.dp)
                        .graphicsLayer {
                            val progress = (scroll.value / collapse).coerceAtMost(1f)
                            alpha = 1f - progress
                            if (motion) { scaleX = 1f - .16f * progress; scaleY = scaleX; transformOrigin = TransformOrigin(0f, .5f) }
                        }, color = c.labelPrimary, style = DshType.xl24.copy(fontSize = 34.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold))
                    content(query)
                }
            }
        }
    }
}

internal class SettingsOrigin { var point = TransformOrigin.Center }
internal val LocalSettingsOrigin = staticCompositionLocalOf<SettingsOrigin?> { null }

private val homeShape = RoundedCornerShape(24.dp)

@Composable
private fun Modifier.homeClick(scale: Float, label: String? = null, onClick: () -> Unit): Modifier {
    val motion = LocalMotion.current
    val origin = LocalSettingsOrigin.current
    val source = remember { SettingsOrigin() }
    return onGloballyPositioned {
        val center = it.boundsInRoot().center
        val size = it.findRootCoordinates().size
        source.point = TransformOrigin(center.x / size.width, center.y / size.height)
    }.clickable(interactionSource = null, indication = if (motion) null else LocalIndication.current,
        role = Role.Button, onClickLabel = label, onClick = {
            origin?.point = source.point
            onClick()
        })
        .then(if (motion) Modifier.mochiPressDeform(scale) else Modifier)
}

@Composable
private fun OverviewButton(icon: Int, label: Int, click: () -> Unit) {
    Box(Modifier.size(48.dp).homeClick(.9f, onClick = click),
        contentAlignment = Alignment.Center) {
        DIcon(icon, size = 22.dp, tint = Dsh.colors.labelPrimary, contentDescription = stringResource(label))
    }
}

internal data class Installation(val linux: Boolean = false, val kit: Boolean = false, val message: Int? = null)

@Composable
internal fun installationSummary(): Installation {
    val context = LocalContext.current
    val activity = context.findActivity() as? ComponentActivity ?: return Installation(message = R.string.overview_unknown)
    val setup = remember(activity) { ViewModelProvider(activity)[LinuxSetupViewModel::class.java] }
    val state by setup.state.collectAsStateWithLifecycle()
    val request by LinuxExtension.request.collectAsStateWithLifecycle()
    val tick = resumeTick()
    val busy = state.busy
    // Only inspect markers. Opening settings must not walk the Linux filesystem to total its size.
    return key(tick, busy, request) {
        val summary by produceState(Installation(message = if (busy) R.string.overview_busy else R.string.overview_check)) {
            if (!busy) value = withContext(Dispatchers.IO) {
                runCatching {
                    val root = LinuxRuntimeInstaller.installedRoot(context)
                    val kit = ProgrammingKit.versions(root)
                    when {
                        root == null -> Installation(message = if (LinuxExtension.needsRepair(context)) R.string.overview_broken else R.string.overview_none)
                        !LinuxExtension.enabled(context, LinuxExtension.Module.Linux) -> Installation(message = R.string.module_disabled)
                        kit.state == ProgrammingKit.State.Broken || kit.v2 == ProgrammingKit.State.Broken -> Installation(true, message = R.string.overview_broken)
                        else -> Installation(true, kit.state == ProgrammingKit.State.Installed && LinuxExtension.kitEnabled(context))
                    }
                }.getOrElse { Installation(message = R.string.overview_broken) }
            }
        }
        summary
    }
}

@Composable
internal fun RuntimeCard(home: HomeViewModel, installed: Installation, open: (Route) -> Unit) {
    val remote by home.remote.collectAsStateWithLifecycle()
    val engine by home.engineState.collectAsStateWithLifecycle()
    val model by home.model.collectAsStateWithLifecycle()
    val host = remote?.host
    val status = when (remote?.state) {
        RemoteState.Connecting -> R.string.overview_starting
        RemoteState.Idle -> R.string.overview_offline
        is RemoteState.Connected -> R.string.overview_connected
        is RemoteState.Failed -> R.string.overview_error
        null -> when (engine) {
            EngineState.Ready -> R.string.engine_ready
            EngineState.Starting -> R.string.overview_starting
            EngineState.Stopped -> R.string.overview_stopped
            is EngineState.Failed -> R.string.overview_error
        }
    }
    val hostLabel = if (remote == null) stringResource(R.string.remote_this_phone) else host?.displayName.orEmpty().ifBlank { stringResource(R.string.overview_unknown) }
    val modelName = if (remote != null) host?.model.orEmpty() else model.choice.let { it.provider?.modelNames?.get(it.model) ?: it.model }
    val env = when {
        remote != null -> stringResource(R.string.set_remote)
        installed.linux -> "Linux v2"
        installed.message == R.string.overview_none -> stringResource(R.string.overview_native)
        else -> stringResource(installed.message ?: R.string.overview_unknown)
    }
    val displayModel = if (modelName == io.github.jackwener.dsh.core.magpie.UNAVAILABLE_MODEL) "—" else modelName
    RuntimePanel(hostLabel, status, displayModel.ifBlank { stringResource(R.string.overview_unknown) }, env, remote != null, open)
}

@Composable
internal fun RuntimePanel(hostLabel: String, status: Int, modelName: String, env: String, remote: Boolean, open: (Route) -> Unit) {
    val c = Dsh.colors
    val ready = status == R.string.engine_ready || status == R.string.overview_connected
    val tone = when { ready -> c.success; status == R.string.overview_error -> c.error
        status == R.string.overview_starting -> c.info; else -> c.labelSecondary }
    val engineTitle = stringResource(R.string.engine)
    Column(Modifier.fillMaxWidth().background(c.bgLayer1, homeShape).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 56.dp).homeClick(.96f) { open(SectionRoute(SettingsSection.Remote)) },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Image(painterResource(R.drawable.sugar_brand), null, Modifier.size(48.dp))
                Column(Modifier.weight(1f)) {
                    Text("SugarDot", style = DshType.base16m.copy(fontSize = 19.sp, fontWeight = FontWeight.Bold), color = c.labelPrimary)
                    Text(hostLabel, style = DshType.xs13, color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Box(Modifier.heightIn(min = 48.dp).widthIn(max = 138.dp).homeClick(.94f, engineTitle) {
                open(if (remote) SectionRoute(SettingsSection.Remote) else SectionRoute(SettingsSection.About, target = engineTitle, panel = engineTitle))
            }, contentAlignment = Alignment.Center) {
                Row(Modifier.padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    when {
                        ready -> DIcon(R.drawable.dsw_check_outline, size = 17.dp, tint = c.positiveInk)
                        status == R.string.overview_starting -> Spinner(14.dp, tone)
                        status == R.string.overview_error -> DIcon(R.drawable.dsw_warning_triangle_outline, size = 16.dp, tint = tone)
                        else -> StateDot(DotKind.Idle)
                    }
                    Text(stringResource(status), color = if (ready) c.positiveInk else lerp(tone, c.labelPrimary, .28f), style = DshType.xs13m)
                }
            }
        }
        HDivider(Modifier.padding(vertical = 9.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            RuntimeMetric(Modifier.weight(1.15f), R.string.overview_model, modelName) {
                open(SectionRoute(if (remote) SettingsSection.Remote else SettingsSection.Model))
            }
            RuntimeMetric(Modifier.weight(1f), R.string.overview_env, env) {
                if (remote) open(SectionRoute(SettingsSection.Remote)) else LinuxExtension.requestManage()
            }
        }
    }
}

@Composable
private fun RuntimeMetric(modifier: Modifier, label: Int, value: String, open: () -> Unit) {
    Column(modifier.heightIn(min = 48.dp).homeClick(.96f, onClick = open).padding(horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
        Text(stringResource(label), color = Dsh.colors.labelSecondary, style = DshType.xxs12)
        Text(value, color = Dsh.colors.labelPrimary, style = DshType.base16m, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal fun DshColors.categoryInk(tone: Color): Color = if (isDark) lerp(tone, labelPrimary, .22f) else when (tone) {
    kindMessages -> Color(0xFF2058BB)
    kindTools -> Color(0xFF6842B5)
    success -> positiveInk
    amber -> Color(0xFF984708)
    else -> labelSecondary
}

private data class Tile(val section: SettingsSection, val tone: Color, val glyph: ShortcutGlyph, val status: String)

@Composable
internal fun CoreTiles(provider: String = "—", usage: String = "—", extensions: String = "—", permissions: String = "—",
                       open: (SettingsSection) -> Unit) {
    val c = Dsh.colors
    val tiles = listOf(
        Tile(SettingsSection.Model, c.kindMessages, ShortcutGlyph.Layers, provider),
        Tile(SettingsSection.Usage, c.success, ShortcutGlyph.Usage, usage),
        Tile(SettingsSection.Extensions, c.kindTools, ShortcutGlyph.Modules, extensions),
        Tile(SettingsSection.Phone, c.amber, ShortcutGlyph.Shield, permissions),
    )
    val single = LocalConfiguration.current.screenWidthDp < 320 || LocalDensity.current.fontScale > 1.35f
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (pair in tiles.chunked(if (single) 1 else 2)) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for ((section, tone, glyph, status) in pair) {
                    Column(Modifier.weight(1f).fillMaxHeight().homeClick(.96f) { open(section) }
                        .background(c.bgLayer1, card).padding(horizontal = 15.dp, vertical = 13.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            ShortcutIcon(glyph, c.categoryInk(tone), Modifier.size(26.dp))
                            DIcon(R.drawable.dsw_chevron_right_outline, size = 15.dp, tint = c.labelTertiary)
                        }
                        Spacer(Modifier.height(9.dp))
                        Text(stringResource(if (section == SettingsSection.Phone) R.string.overview_access else section.label),
                            color = c.labelPrimary, style = DshType.base16m.copy(fontWeight = FontWeight.SemiBold))
                        Spacer(Modifier.height(2.dp))
                        Text(status, style = DshType.xs13, color = c.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

private fun overviewIcon(icon: Int) = when (icon) {
    R.drawable.dsw_context_injection_outline -> R.drawable.sugar_line_sliders
    R.drawable.dsw_enhance_outline -> R.drawable.sugar_line_chip
    R.drawable.dsw_skill_outline -> R.drawable.sugar_line_experience
    R.drawable.dsw_clock_outline -> R.drawable.sugar_line_clock
    R.drawable.dsw_share_outline -> R.drawable.sugar_line_link
    R.drawable.dsw_folder_open_outline -> R.drawable.sugar_line_folder
    else -> icon
}

@Composable
internal fun OverviewGroup(content: @Composable ColumnScope.() -> Unit) {
    val surface = if (LocalOverview.current) Modifier.clip(homeShape).background(Dsh.colors.bgLayer1) else
        Modifier.clip(card).background(Dsh.colors.bgLayer1).border(1.dp, Dsh.colors.borderL2, card)
    Column(Modifier.fillMaxWidth().then(surface), content = content)
}

@Composable
internal fun OverviewRow(title: String, icon: Int, click: (() -> Unit)?, arrow: Boolean = true,
    stackTrailing: Boolean = false, trailing: @Composable () -> Unit = {}) {
    val c = Dsh.colors
    val tone = when (icon) {
        R.drawable.sugar_night, R.drawable.dsw_skill_outline, R.drawable.dsw_context_injection_outline -> c.kindTools
        R.drawable.dsw_share_outline, R.drawable.sugar_gallery, R.drawable.dsw_code_outline -> c.success
        R.drawable.dsw_shield_outline, R.drawable.dsw_folder_open_outline -> c.amber
        R.drawable.dsw_info_outline -> c.labelSecondary
        else -> c.kindMessages
    }
    val home = LocalOverview.current
    val action = when {
        click == null -> Modifier
        home -> Modifier.homeClick(.978f, onClick = click)
        else -> Modifier.pressable(click, Radius.md)
    }
    Row(Modifier.fillMaxWidth().heightIn(min = if (home) 58.dp else 52.dp).then(action)
        .padding(horizontal = 12.dp, vertical = if (click == null) 2.dp else 8.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(29.dp), contentAlignment = Alignment.Center) {
            DIcon(overviewIcon(icon), size = 22.dp, tint = if (home) c.labelSecondary else c.categoryInk(tone))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = if (home) DshType.base16m else DshType.s14m, color = c.labelPrimary)
            if (stackTrailing) {
                Spacer(Modifier.height(4.dp))
                trailing()
            }
        }
        if (!stackTrailing) trailing()
        if (arrow) DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary)
    }
}

@Composable
internal fun InstallationRow(state: Installation) {
    val c = Dsh.colors
    val compact = LocalConfiguration.current.screenWidthDp < 370 || LocalDensity.current.fontScale > 1.1f || !isZh()
    OverviewRow(stringResource(R.string.overview_install), R.drawable.dsw_enhance_outline, LinuxExtension::requestManage,
        stackTrailing = LocalConfiguration.current.screenWidthDp < 350 || LocalDensity.current.fontScale > 1.15f) {
        if (state.message != null) Text(stringResource(R.string.install_linux_status, stringResource(state.message)),
            color = if (state.message == R.string.overview_broken) c.error else c.labelSecondary,
            style = DshType.xxs12, modifier = Modifier.widthIn(max = 100.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        else {
            val status = when {
                !state.kit -> "Linux"
                compact -> "Linux + Android"
                else -> "Linux + " + stringResource(R.string.overview_kit)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                DIcon(R.drawable.dsw_check_outline, size = 14.dp, tint = c.positiveInk)
                Text(status, color = c.labelSecondary, style = DshType.xxs12)
            }
        }
    }
}

@Composable
internal fun OverviewChoice(title: Int, icon: Int, names: List<String>, selected: Int, select: (Int) -> Unit) {
    val c = Dsh.colors
    var show by remember { mutableStateOf(false) }
    OverviewRow(stringResource(title), icon, { show = true }) {
        Text(names[selected], Modifier.widthIn(max = 128.dp), color = c.labelSecondary,
            style = DshType.xxs12, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (show) CapabilitySheet({ show = false }) { modifier ->
        Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).selectableGroup()) {
            names.forEachIndexed { i, name ->
                val chosen = i == selected
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.md)
                    .selectable(chosen, role = Role.RadioButton) { show = false; if (!chosen) select(i) }
                    .padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f), color = if (chosen) c.selectedInk else c.labelPrimary, style = DshType.s14m)
                    DRadioButton(chosen, null)
                }
            }
        }
    }
}

@Composable
internal fun rememberSettingHint(): (String) -> Unit {
    val host = rememberFeedback()
    return { host.show(it) }
}

@Composable
internal fun BusySwitch(steer: Boolean, change: (Boolean) -> Unit) {
    val c = Dsh.colors
    val motion = LocalMotion.current
    val showHint = rememberSettingHint()
    val edges = jellyEdges(if (steer) 1 else 0, motion)
    val start by edges.start
    val end by edges.end
    val fraction = ((start + end) * .5f).coerceIn(0f, 1f)
    val fontScale = LocalDensity.current.fontScale
    val large = fontScale > 1.22f || !isZh() || LocalConfiguration.current.screenWidthDp < 335
    @Composable fun Control(modifier: Modifier) {
        Box(modifier.heightIn(min = 48.dp).selectableGroup(), contentAlignment = Alignment.CenterStart) {
            Canvas(Modifier.matchParentSize()) {
                val stroke = 1.dp.toPx()
                val outerHeight = size.height - 8.dp.toPx()
                val half = size.width / 2f
                // The fill and outline meet on the same arc, including at either resting edge.
                val left = (half * start).coerceAtLeast(0f) + stroke / 2
                val right = (half * (1f + end)).coerceAtMost(size.width) - stroke / 2
                val tint = lerp(c.kindMessages, c.kindTools, fraction)
                drawRoundRect(lerp(c.bgLayer1, tint, if (c.isDark) .29f else .19f),
                    topLeft = Offset(if (layoutDirection == LayoutDirection.Ltr) left else size.width - right, (size.height - outerHeight) / 2f),
                    size = androidx.compose.ui.geometry.Size(right - left, outerHeight),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(outerHeight / 2))
                drawRoundRect(c.labelPrimary.copy(alpha = if (c.isDark) .31f else .21f),
                    topLeft = Offset(stroke / 2, (size.height - outerHeight) / 2),
                    size = androidx.compose.ui.geometry.Size(size.width - stroke, outerHeight),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(outerHeight / 2), style = Stroke(stroke))
            }
            Row(Modifier.fillMaxWidth()) {
                for (i in 0..1) {
                    val chosen = steer == (i == 1)
                    val category = if (i == 1) c.kindTools else c.kindMessages
                    val active = if (c.isDark) lerp(category, c.labelPrimary, .4f) else c.categoryInk(category)
                    val ink = lerp(c.labelSecondary, active, if (i == 1) fraction else 1f - fraction)
                    val option = stringResource(if (i == 0) R.string.busy_queue_short else R.string.busy_steer_short)
                    val hint = stringResource(if (i == 0) R.string.busy_queue_hint else R.string.busy_steer_hint)
                    Row(Modifier.weight(1f).heightIn(min = 48.dp)
                        .selectable(selected = chosen, interactionSource = remember { MutableInteractionSource() },
                            indication = null, role = Role.RadioButton) {
                                if (!chosen) {
                                    change(i == 1)
                                    showHint(option)
                                }
                            }
                        .semantics { contentDescription = hint }.padding(vertical = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                        DIcon(if (i == 0) R.drawable.dsw_queue_outline else R.drawable.dsw_send_outline,
                            size = 14.dp, tint = ink)
                        Text(option,
                            style = DshType.xxs12m, color = ink)
                    }
                }
            }

        }
    }
    OverviewRow(stringResource(R.string.busy_send_short), R.drawable.dsw_send_outline, null, arrow = false) {
        if (!large) Control(Modifier.width(136.dp))
    }
    if (large) Control(Modifier.fillMaxWidth().padding(horizontal = 12.dp))
}
