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
import androidx.compose.ui.window.PopupPositionProvider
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
private val LocalMotion = staticCompositionLocalOf { false }
private val card = RoundedCornerShape(18.dp)
private val ease = CubicBezierEasing(.2f, .85f, .3f, 1f)

@Composable
internal fun SettingsOverview(back: () -> Unit, content: @Composable (String) -> Unit) {
    val c = if (Dsh.colors.isDark) Dsh.colors else SettingsDsh
    val motion = rememberHomeMotion()
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val scroll = rememberScrollState()
    val results = rememberScrollState()
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    fun close() { focus.clearFocus(); searching = false; query = "" }
    BackHandler(searching) { close() }
    LaunchedEffect(query) { if (query.isNotBlank()) results.scrollTo(0) }
    CompositionLocalProvider(LocalOverview provides true, LocalMotion provides motion, LocalSugarSettings provides true,
        LocalDshColors provides c) {
        MaterialTheme(colorScheme = schemeOf(c)) {
            Column(Modifier.fillMaxSize().background(c.bgBase).background(Brush.verticalGradient(
                0f to c.kindMessages.copy(if (c.isDark) .055f else .11f), .38f to Color.Transparent)).statusBarsPadding().imePadding()
                .navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.widthIn(max = 640.dp).fillMaxWidth().heightIn(min = 64.dp).padding(start = 6.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconBtn(R.drawable.dsw_chevron_left_outline, { if (searching) close() else back() },
                        size = 48.dp, iconSize = 20.dp, tint = c.labelPrimary, contentDescription = stringResource(R.string.back))
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        if (!searching) Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.settings), Modifier.weight(1f), color = c.labelPrimary,
                                style = DshType.xl24.copy(fontWeight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Box(Modifier.size(48.dp).pressable({ searching = true }, Radius.md), contentAlignment = Alignment.Center) {
                                Box(Modifier.size(40.dp).background(c.bgLayer1.copy(.84f), Radius.md), contentAlignment = Alignment.Center) {
                                    DIcon(R.drawable.dsw_search_outline, size = 20.dp, tint = c.labelPrimary,
                                        contentDescription = stringResource(R.string.settings_search_hint))
                                }
                            }
                        }
                        androidx.compose.animation.AnimatedVisibility(searching,
                            enter = expandHorizontally(tween(if (motion) 310 else 0, easing = ease), expandFrom = Alignment.End) + fadeIn(tween(if (motion) 180 else 0)),
                            exit = shrinkHorizontally(tween(if (motion) 150 else 0), shrinkTowards = Alignment.End) + fadeOut(tween(if (motion) 120 else 0))) {
                            SettingsSearch(query, Modifier.focusRequester(requester), ::close) { query = it.take(160) }
                            LaunchedEffect(searching) { if (searching) requester.requestFocus() }
                        }
                    }
                }
                Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().weight(1f)
                    .verticalScroll(if (query.isBlank()) scroll else results).padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp)) {
                    content(query)
                }
            }
        }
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
                    val kit = ProgrammingKit.state(root)
                    when {
                        root == null -> Installation(message = if (LinuxExtension.needsRepair(context)) R.string.overview_broken else R.string.overview_none)
                        kit == ProgrammingKit.State.Broken -> Installation(true, message = R.string.overview_broken)
                        else -> Installation(true, kit == ProgrammingKit.State.Installed)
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
    Column(Modifier.fillMaxWidth().shadow(2.dp, card, ambientColor = c.info.copy(.13f), spotColor = c.info.copy(.1f))
        .background(Brush.linearGradient(listOf(c.bgLayer1, lerp(c.bgLayer1, c.kindMessages, .07f))), card)
        .border(1.dp, c.bgLayer1.copy(.65f), card).padding(horizontal = 14.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 50.dp).pressable({ open(SectionRoute(SettingsSection.Remote)) }),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Image(painterResource(R.drawable.sugar_brand), null, Modifier.size(38.dp))
                Column(Modifier.weight(1f)) {
                    Text("SugarDot", style = DshType.base16m.copy(fontWeight = FontWeight.Bold), color = c.labelPrimary)
                    Text(BuildConfig.VERSION_NAME + " · " + hostLabel, style = DshType.xxxs11, color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Box(Modifier.heightIn(min = 48.dp).widthIn(max = 138.dp).pressable({
                open(if (remote != null) SectionRoute(SettingsSection.Remote) else SectionRoute(SettingsSection.About, target = engineTitle, panel = engineTitle))
            }, onClickLabel = engineTitle), contentAlignment = Alignment.Center) {
                Row(Modifier.background(tone.copy(.12f), CircleShape).padding(horizontal = 11.dp, vertical = 5.dp),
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
        HDivider(Modifier.padding(vertical = 5.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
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
    Row(modifier.heightIn(min = 48.dp).pressable(open), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        DIcon(icon, size = 17.dp, tint = Dsh.colors.labelSecondary)
        Column(Modifier.weight(1f)) {
            Text(stringResource(label), color = Dsh.colors.labelSecondary, style = DshType.xxxs11)
            Text(value, color = Dsh.colors.labelPrimary, style = DshType.xxs12m, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
private data class Tile(val section: SettingsSection, val hint: Int, val tone: Color)

@Composable
internal fun CoreTiles(open: (SettingsSection) -> Unit) {
    val c = Dsh.colors
    Text(stringResource(R.string.overview_core), Modifier.padding(start = 4.dp, top = 17.dp, bottom = 8.dp),
        style = DshType.xs13m, color = c.labelSecondary)
    val tiles = listOf(Tile(SettingsSection.Model, R.string.overview_services, c.kindMessages),
        Tile(SettingsSection.Usage, R.string.overview_usage, c.success), Tile(SettingsSection.Extensions, R.string.overview_extensions, c.kindTools),
        Tile(SettingsSection.Phone, R.string.overview_phone, c.amber))
    val large = LocalDensity.current.fontScale > 1.45f || LocalConfiguration.current.screenWidthDp < 320
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        for (pair in tiles.chunked(if (large) 1 else 2)) Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            for ((section, hint, tone) in pair) {
                val ink = lerp(tone, c.labelPrimary, .22f)
                Column(Modifier.weight(1f).fillMaxHeight().heightIn(min = 104.dp).clip(card)
                    .background(Brush.linearGradient(listOf(lerp(c.bgLayer1, tone, .055f), lerp(c.bgLayer1, tone, if (c.isDark) .13f else .16f))))
                    .border(1.dp, tone.copy(.19f), card).pressable({ open(section) }, card)
                    .padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Box(Modifier.size(35.dp).background(tone.copy(.16f), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                            DIcon(if (section == SettingsSection.Phone) R.drawable.dsw_shield_outline else section.icon, size = 20.dp, tint = ink)
                        }
                        DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = ink.copy(.64f))
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(if (section == SettingsSection.Phone) R.string.overview_access else section.label),
                                color = c.labelPrimary, style = DshType.s14m.copy(fontWeight = FontWeight.SemiBold))
                            Text(stringResource(hint), style = DshType.xxxs11, color = c.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (LocalDensity.current.fontScale <= 1.2f && LocalConfiguration.current.screenWidthDp >= 350) TileArt(section, tone)
                    }
                }
            }
        }
    }
}

@Composable
private fun TileArt(section: SettingsSection, tone: Color) {
    val color = tone.copy(.76f)
    Canvas(Modifier.size(35.dp)) {
        val unit = size.width / 36f
        fun point(x: Int, y: Int) = Offset(x * unit, y * unit)
        val line = Stroke(1.55f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun path(points: List<Offset>) = Path().apply {
            moveTo(points[0].x, points[0].y)
            for (i in 1..points.lastIndex) lineTo(points[i].x, points[i].y)
        }
        when (section) {
            SettingsSection.Model -> {
                drawPath(path(listOf(point(4, 11), point(18, 4), point(32, 11), point(18, 18), point(4, 11))), color, style = line)
                for (y in listOf(18, 25)) drawPath(path(listOf(point(4,y), point(18,y+7), point(32,y))), color, style = line)
            }
            SettingsSection.Usage -> {
                drawPath(path(listOf(point(1,27), point(8,22), point(14,24), point(22,14), point(27,17), point(34,7))), color, style = line)
                drawCircle(color, 2.5f * unit, point(34,7))
                drawLine(color.copy(.28f), point(1,30), point(35,30), unit)
            }
            SettingsSection.Extensions -> for (x in listOf(5,20)) for (y in listOf(5,20)) {
                if (x == 20 && y == 20) {
                    drawLine(color, point(21,25), point(30,25), line.width)
                    drawLine(color, point(25,21), point(25,30), line.width)
                } else drawRoundRect(color, point(x,y), androidx.compose.ui.geometry.Size(10*unit,10*unit),
                    androidx.compose.ui.geometry.CornerRadius(3*unit), style = line)
            }
            else -> {
                val shield = path(listOf(point(18,3), point(30,8), point(30,17))).apply {
                    cubicTo(30*unit,24*unit,25*unit,29*unit,18*unit,33*unit)
                    cubicTo(11*unit,29*unit,6*unit,24*unit,6*unit,17*unit)
                    lineTo(6*unit,8*unit); close()
                }
                drawPath(shield, color, style = line)
                drawPath(path(listOf(point(12,17),point(16,21),point(24,13))), color, style = line)
            }
        }
    }
}

@Composable
internal fun OverviewGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(card).background(Dsh.colors.bgLayer1).border(1.dp, Dsh.colors.borderL2, card), content = content)
}

@Composable
internal fun OverviewRow(title: String, icon: Int, click: (() -> Unit)?, arrow: Boolean = true,
    subtitle: String? = null, trailing: @Composable () -> Unit = {}) {
    val c = Dsh.colors
    val tone = when (icon) {
        R.drawable.sugar_night, R.drawable.dsw_skill_outline, R.drawable.dsw_clock_outline, R.drawable.dsw_context_injection_outline -> c.kindTools
        R.drawable.dsw_share_outline, R.drawable.sugar_gallery, R.drawable.dsw_code_outline -> c.success
        R.drawable.dsw_shield_outline, R.drawable.dsw_folder_open_outline -> c.amber
        R.drawable.dsw_info_outline -> c.labelSecondary
        else -> c.kindMessages
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).then(if (click != null) Modifier.pressable(click, Radius.md) else Modifier)
        .padding(horizontal = 12.dp, vertical = if (click == null) 2.dp else 8.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(29.dp).background(tone.copy(.13f), RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
            DIcon(icon, size = 17.dp, tint = lerp(tone, c.labelPrimary, .19f))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = DshType.s14m, color = c.labelPrimary)
            if (subtitle != null) Text(subtitle, style = DshType.xxs12, color = c.labelSecondary)
        }
        trailing()
        if (arrow) DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary)
    }
}

@Composable
internal fun InstallationRow(state: Installation) {
    val c = Dsh.colors
    val compact = LocalConfiguration.current.screenWidthDp < 370 || LocalDensity.current.fontScale > 1.1f || !isZh()
    OverviewRow(stringResource(R.string.overview_install), R.drawable.dsw_code_outline, LinuxExtension::requestManage,
        subtitle = stringResource(R.string.install_search_builtin)) {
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
                        Text(tag, color = lerp(c.success, c.labelPrimary, .27f), style = DshType.xxxs11m)
                    }
                }
            }
        }
    }
}
private class ChoicePosition(private val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
        popupContentSize: IntSize): IntOffset {
        val x = if (layoutDirection == LayoutDirection.Ltr) anchorBounds.right - popupContentSize.width else anchorBounds.left
        val above = anchorBounds.top - popupContentSize.height - gap
        val below = anchorBounds.bottom + gap
        val y = if (above >= gap || anchorBounds.top > windowSize.height - anchorBounds.bottom) above else below
        return IntOffset(x.coerceIn(gap, (windowSize.width - popupContentSize.width - gap).coerceAtLeast(gap)),
            y.coerceIn(gap, (windowSize.height - popupContentSize.height - gap).coerceAtLeast(gap)))
    }
}

@Composable
internal fun OverviewChoice(title: Int, icon: Int, names: List<String>, selected: Int, select: (Int) -> Unit) {
    val c = Dsh.colors
    val motion = LocalMotion.current
    var show by remember { mutableStateOf(false) }
    val gap = with(LocalDensity.current) { 8.dp.roundToPx() }
    val position = remember(gap) { ChoicePosition(gap) }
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

// Informational feedback stays in the lower middle of the window as the settings row scrolls.
internal object BusyHintPosition : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
        popupContentSize: IntSize): IntOffset {
        val x = (windowSize.width - popupContentSize.width).coerceAtLeast(0) / 2
        val y = windowSize.height * 7 / 10 - popupContentSize.height / 2
        return IntOffset(x, y.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0)))
    }
}

/** One transient, window-relative confirmation. Repeat taps replace it and restart the accessible timeout. */
@Composable
internal fun rememberSettingHint(): (String) -> Unit {
    val c = Dsh.colors
    var message by remember { mutableStateOf("") }
    var tap by remember { mutableIntStateOf(0) }
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(tap) {
        if (tap == 0) return@LaunchedEffect
        kotlinx.coroutines.delay(accessibility?.calculateRecommendedTimeoutMillis(2600L, containsText = true) ?: 2600L)
        message = ""
    }
    if (message.isNotEmpty()) {
        Popup(BusyHintPosition, onDismissRequest = { message = "" },
            properties = PopupProperties(focusable = false, dismissOnClickOutside = false)) {
            Text(message, Modifier.widthIn(max = 264.dp).padding(4.dp).shadow(4.dp, Radius.md)
                .background(c.bgLayer1, Radius.md).border(1.dp, c.borderL2, Radius.md)
                .padding(horizontal = 12.dp, vertical = 9.dp), style = DshType.xs13, color = c.labelPrimary)
        }
    }
    return { text -> message = text; tap++ }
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
                    val active = lerp(if (i == 1) c.kindTools else c.kindMessages, c.labelPrimary, .4f)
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
