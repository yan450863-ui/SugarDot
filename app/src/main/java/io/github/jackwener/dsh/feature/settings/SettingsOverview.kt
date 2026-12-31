package io.github.jackwener.dsh.feature.settings

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import ui.feice.mochi.effect.elastic.mochiPressDeform
import ui.feice.mochi.effect.glow.mochiPressIndication
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import androidx.compose.ui.draw.shadow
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
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import io.github.jackwener.dsh.BuildConfig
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
            Column(Modifier.fillMaxSize().background(c.bgBase).drawWithCache {
                val light = Brush.radialGradient(listOf(c.kindMessages.copy(.19f), Color.Transparent),
                    Offset(0f, 80.dp.toPx()), 360.dp.toPx())
                val violet = Brush.radialGradient(listOf(c.kindTools.copy(.15f), Color.Transparent),
                    Offset(size.width, 230.dp.toPx()), 350.dp.toPx())
                val mint = Brush.radialGradient(listOf(c.success.copy(.11f), Color.Transparent),
                    Offset(0f, 630.dp.toPx()), 320.dp.toPx())
                onDrawBehind { drawRect(light); drawRect(violet); drawRect(mint) }
            }.statusBarsPadding().imePadding().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                val surface by animateFloatAsState(if (compact || searching) 1f else 0f,
                    tween(if (motion) 170 else 0), label = "overviewBar")
                Row(Modifier.widthIn(max = 640.dp).fillMaxWidth().background(c.bgBase.copy(.78f * surface))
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

private val homeShape = RoundedCornerShape(24.dp)

@Composable
private fun Modifier.homeClick(shape: Shape, scale: Float, label: String? = null, onClick: () -> Unit): Modifier {
    val motion = LocalMotion.current
    val source = remember { MutableInteractionSource() }
    val ink = Dsh.colors.kindMessages
    val feedback = mochiPressIndication(shape, overlay = ink.copy(.08f), glow = Color.White.copy(.38f))
    return clickable(source, indication = null, role = Role.Button, onClickLabel = label, onClick = onClick)
        .then(if (motion) Modifier.mochiPressDeform(scale) else Modifier)
        .indication(source, if (motion) feedback else LocalIndication.current)
}

@Composable
private fun Modifier.glass(shape: Shape = homeShape, tint: Color = Dsh.colors.bgLayer1): Modifier {
    val c = Dsh.colors
    val edge = if (c.isDark) .23f else .96f
    return shadow(6.dp, shape, ambientColor = c.kindMessages.copy(.14f), spotColor = c.kindTools.copy(.12f))
        .background(Brush.linearGradient(listOf(c.bgLayer1.copy(.94f), tint.copy(.72f))))
        .border(1.dp, Brush.linearGradient(listOf(Color.White.copy(edge), Color.White.copy(edge * .25f),
            c.kindMessages.copy(.15f))), shape)
}

@Composable
private fun OverviewButton(icon: Int, label: Int, click: () -> Unit) {
    Box(Modifier.size(48.dp).homeClick(CircleShape, .9f, onClick = click).padding(3.dp).glass(CircleShape),
        contentAlignment = Alignment.Center) {
        DIcon(icon, size = 21.dp, tint = Dsh.colors.labelPrimary, contentDescription = stringResource(label))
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
    val c = Dsh.colors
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
    val ready = status == R.string.engine_ready || status == R.string.overview_connected
    val tone = when { ready -> c.success; status == R.string.overview_error -> c.error
        status == R.string.overview_starting -> c.info; else -> c.labelSecondary }
    val engineTitle = stringResource(R.string.engine)
    val hostLabel = if (remote == null) stringResource(R.string.remote_this_phone) else host?.displayName.orEmpty().ifBlank { stringResource(R.string.overview_unknown) }
    val modelName = if (remote != null) host?.model.orEmpty() else model.choice.let { it.provider?.modelNames?.get(it.model) ?: it.model }
    val env = when {
        remote != null -> hostLabel
        installed.linux -> "Linux v2"
        installed.message == R.string.overview_none -> stringResource(R.string.overview_native)
        else -> stringResource(installed.message ?: R.string.overview_unknown)
    }
    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(28.dp), lerp(c.bgLayer1, c.kindMessages, .24f))
        .drawWithCache {
            val w = size.width
            val h = size.height
            val ribbon = Path().apply {
                moveTo(0f, .8f * h)
                cubicTo(.36f * w, -.05f * h, .58f * w, h, w, .18f * h)
                lineTo(w, h); lineTo(0f, h); close()
            }
            val light = Brush.linearGradient(listOf(Color(0xFF41DAD8).copy(.3f), c.kindMessages.copy(.18f), c.kindTools.copy(.32f)))
            onDrawBehind {
                drawPath(ribbon, light)
                drawPath(ribbon, Color.White.copy(if (c.isDark) .18f else .72f), style = Stroke(1.dp.toPx()))
            }
        }.padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 54.dp).homeClick(card, .96f) { open(SectionRoute(SettingsSection.Remote)) },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Image(painterResource(R.drawable.sugar_brand), null, Modifier.size(50.dp))
                Column(Modifier.weight(1f)) {
                    Text("SugarDot", style = DshType.base16m.copy(fontWeight = FontWeight.Bold), color = c.labelPrimary)
                    Text(BuildConfig.VERSION_NAME + " · " + hostLabel, style = DshType.xxxs11, color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Box(Modifier.heightIn(min = 48.dp).widthIn(max = 138.dp).homeClick(CircleShape, .94f, engineTitle) {
                open(if (remote != null) SectionRoute(SettingsSection.Remote) else SectionRoute(SettingsSection.About, target = engineTitle, panel = engineTitle))
            }, contentAlignment = Alignment.Center) {
                Row(Modifier.background(c.bgLayer1.copy(.62f), CircleShape).background(tone.copy(.12f), CircleShape).padding(horizontal = 11.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    val pulse = if (ready && LocalMotion.current) rememberInfiniteTransition(label = "engine").animateFloat(0f, 1f,
                        infiniteRepeatable(tween(1350), RepeatMode.Reverse), label = "halo") else null
                    Canvas(Modifier.size(9.dp)) {
                        val p = pulse?.value ?: 0f
                        drawCircle(tone.copy(.25f - p * .15f), (6 + p * 2).dp.toPx())
                        drawCircle(tone, 3.5.dp.toPx())
                    }
                    Text(stringResource(status), color = lerp(tone, c.labelPrimary, .28f), style = DshType.xxs12m)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.background(c.bgLayer1.copy(.72f), card).border(1.dp, Color.White.copy(if (c.isDark) .13f else .67f), card)
            .padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            RuntimeMetric(Modifier.weight(1.3f), R.drawable.dsw_database_outline, R.string.overview_model,
                modelName.ifBlank { stringResource(R.string.overview_unknown) }) { open(SectionRoute(if (remote == null) SettingsSection.Model else SettingsSection.Remote)) }
            Box(Modifier.width(1.dp).height(30.dp).background(c.borderL2))
            RuntimeMetric(Modifier.weight(1f).padding(start = 10.dp), R.drawable.dsw_code_outline, R.string.overview_env, env) {
                if (remote == null) LinuxExtension.requestManage() else open(SectionRoute(SettingsSection.Remote))
            }
        }
    }
}

@Composable
private fun RuntimeMetric(modifier: Modifier, icon: Int, label: Int, value: String, open: () -> Unit) {
    Row(modifier.heightIn(min = 48.dp).homeClick(card, .96f, onClick = open), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        DIcon(icon, size = 18.dp, tint = Dsh.colors.categoryInk(Dsh.colors.kindMessages))
        Column(Modifier.weight(1f)) {
            Text(stringResource(label), color = Dsh.colors.labelSecondary, style = DshType.xxxs11)
            Text(value, color = Dsh.colors.labelPrimary, style = DshType.xxs12m, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
// Keep the four category identities legible independently of the decorative gradient.
internal fun DshColors.categoryInk(tone: Color): Color = if (isDark) lerp(tone, labelPrimary, .22f) else when (tone) {
    kindMessages -> Color(0xFF2058BB)
    kindTools -> Color(0xFF6842B5)
    success -> positiveInk
    amber -> Color(0xFF984708)
    else -> labelSecondary
}

private data class Tile(val section: SettingsSection, val hint: Int, val tone: Color, val glyph: CrystalGlyph)

@Composable
internal fun CoreTiles(open: (SettingsSection) -> Unit) {
    val c = Dsh.colors
    Text(stringResource(R.string.overview_core), Modifier.padding(start = 4.dp, top = 17.dp, bottom = 8.dp),
        style = DshType.xs13m, color = c.labelSecondary)
    val tiles = listOf(
        Tile(SettingsSection.Model, R.string.overview_services, c.kindMessages, CrystalGlyph.Layers),
        Tile(SettingsSection.Usage, R.string.overview_usage, c.success, CrystalGlyph.Usage),
        Tile(SettingsSection.Extensions, R.string.overview_extensions, c.kindTools, CrystalGlyph.Modules),
        Tile(SettingsSection.Phone, R.string.overview_phone, c.amber, CrystalGlyph.Shield),
    )
    val large = LocalDensity.current.fontScale > 1.45f || LocalConfiguration.current.screenWidthDp < 320
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        for (pair in tiles.chunked(if (large) 1 else 2)) Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            for ((section, hint, tone, glyph) in pair) {
                Column(Modifier.weight(1f).fillMaxHeight().heightIn(min = 112.dp)
                    .homeClick(homeShape, .94f) { open(section) }
                    .shadow(6.dp, homeShape, ambientColor = glyph.accent.copy(.22f), spotColor = glyph.accent.copy(.19f))
                    .crystalSurface(c, glyph.accent)
                    .background(Brush.linearGradient(listOf(Color.White.copy(if (c.isDark) .06f else .45f),
                        Color.Transparent, glyph.accent.copy(.24f))))
                    .border(1.dp, Brush.linearGradient(listOf(Color.White.copy(if (c.isDark) .25f else .96f),
                        glyph.accent.copy(.32f))), homeShape)
                    .padding(horizontal = 15.dp, vertical = 12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        CrystalIcon(glyph, Modifier.size(40.dp))
                        DIcon(R.drawable.dsw_chevron_right_outline, size = 16.dp, tint = c.categoryInk(tone))
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(if (section == SettingsSection.Phone) R.string.overview_access else section.label),
                        color = c.labelPrimary, style = DshType.base16m.copy(fontWeight = FontWeight.SemiBold))
                    Text(stringResource(hint), style = DshType.xxs12, color = c.labelSecondary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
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
    val surface = if (LocalOverview.current) Modifier.glass() else
        Modifier.clip(card).background(Dsh.colors.bgLayer1).border(1.dp, Dsh.colors.borderL2, card)
    Column(Modifier.fillMaxWidth().then(surface), content = content)
}

@Composable
internal fun OverviewRow(title: String, icon: Int, click: (() -> Unit)?, arrow: Boolean = true,
    subtitle: String? = null, stackTrailing: Boolean = false, trailing: @Composable () -> Unit = {}) {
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
        home -> Modifier.homeClick(card, .978f, onClick = click)
        else -> Modifier.pressable(click, Radius.md)
    }
    Row(Modifier.fillMaxWidth().heightIn(min = if (home) 58.dp else 52.dp).then(action)
        .padding(horizontal = 12.dp, vertical = if (click == null) 2.dp else 8.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(if (home) Modifier.size(31.dp).background(tone.copy(.12f), RoundedCornerShape(11.dp)) else Modifier.size(29.dp), contentAlignment = Alignment.Center) {
            DIcon(overviewIcon(icon), size = if (home) 20.dp else 22.dp, tint = c.categoryInk(tone))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = if (home) DshType.base16m else DshType.s14m, color = c.labelPrimary)
            if (subtitle != null) Text(subtitle, style = DshType.xxs12, color = c.labelSecondary)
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
        subtitle = stringResource(R.string.install_search_builtin),
        stackTrailing = LocalConfiguration.current.screenWidthDp < 350 || LocalDensity.current.fontScale > 1.15f) {
        if (state.message != null) Text(stringResource(R.string.install_linux_status, stringResource(state.message)),
            color = if (state.message == R.string.overview_broken) c.error else c.labelSecondary,
            style = DshType.xxs12, modifier = Modifier.widthIn(max = 100.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        else {
            val tags = if (compact) listOf(if (state.kit) "Linux + Android" else "Linux")
                else listOfNotNull("Linux", if (state.kit) stringResource(R.string.overview_kit) else null)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                tags.forEach { tag ->
                    Row(Modifier.background(c.success.copy(.10f), CircleShape).padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        DIcon(R.drawable.dsw_check_outline, size = 12.dp, tint = c.success)
                        Text(tag, color = if (c.isDark) lerp(c.success, c.labelPrimary, .27f) else c.positiveInk, style = DshType.xxxs11m)
                    }
                }
            }
        }
    }
}
@Composable
internal fun OverviewChoice(title: Int, icon: Int, names: List<String>, selected: Int, select: (Int) -> Unit) {
    val c = Dsh.colors
    val motion = LocalMotion.current
    var show by remember { mutableStateOf(false) }
    val gap = with(LocalDensity.current) { 8.dp.roundToPx() }
    val position = remember(gap) { AnchoredMenuPosition(aboveFirst = true, gap = gap, margin = gap) }
    Box {
        OverviewRow(stringResource(title), icon, { show = true }, arrow = false) {
            Text(names.getOrElse(selected) { names.first() }, Modifier.widthIn(max = 128.dp), color = c.labelSecondary,
                style = DshType.xxs12, maxLines = 1, overflow = TextOverflow.Ellipsis)
            DIcon(R.drawable.dsw_chevrons_up_down_outline, size = 14.dp, tint = c.labelSecondary)
        }
        if (show) Popup(position, onDismissRequest = { show = false }, properties = PopupProperties(focusable = true)) {
            val progress = remember { Animatable(if (motion) 0f else 1f) }
            LaunchedEffect(Unit) { if (motion) progress.animateTo(1f, tween(280, easing = ease)) }
            Column(Modifier.padding(6.dp).width(230.dp).heightIn(max = (LocalConfiguration.current.screenHeightDp * .65f).dp)
                .graphicsLayer {
                    val value = progress.value
                    alpha = value
                    scaleX = .89f + value * .11f
                    scaleY = scaleX
                    transformOrigin = TransformOrigin(1f, 1f)
                    translationY = (1f - value) * 9.dp.toPx()
                }.shadow(7.dp, card).background(c.bgLayer1, card).border(1.dp, c.borderL2, card)
                .verticalScroll(rememberScrollState()).padding(6.dp).selectableGroup()) {
                names.forEachIndexed { i, name ->
                    val chosen = i == selected
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.md)
                        .background(if (chosen) c.selectedFill else Color.Transparent)
                        .selectable(chosen, role = Role.RadioButton) { show = false; if (!chosen) select(i) }
                        .padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(name, Modifier.weight(1f), color = if (chosen) c.selectedInk else c.labelPrimary, style = DshType.s14m)
                        if (chosen) DIcon(R.drawable.dsw_check_outline, size = 17.dp, tint = c.selectedInk)
                    }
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
                    val hint = stringResource(if (i == 0) R.string.busy_queue_hint else R.string.busy_steer_hint)
                    Row(Modifier.weight(1f).heightIn(min = 48.dp)
                        .selectable(selected = chosen, interactionSource = remember { MutableInteractionSource() },
                            indication = null, role = Role.RadioButton) {
                                showHint(hint)
                                if (!chosen) change(i == 1)
                            }
                        .semantics { contentDescription = hint }.padding(vertical = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                        DIcon(if (i == 0) R.drawable.dsw_queue_outline else R.drawable.dsw_send_outline,
                            size = 14.dp, tint = ink)
                        Text(stringResource(if (i == 0) R.string.busy_queue_short else R.string.busy_steer_short),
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
