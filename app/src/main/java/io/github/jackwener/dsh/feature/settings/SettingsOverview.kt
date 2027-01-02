package io.github.jackwener.dsh.feature.settings

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import ui.feice.mochi.effect.elastic.mochiPressDeform
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.Role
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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.github.jackwener.dsh.feature.conversation.ProcessKind
import io.github.jackwener.dsh.core.provider.ModelVision
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val LocalOverview = staticCompositionLocalOf { false }
internal val LocalMotion = staticCompositionLocalOf { false }
private val card @Composable get() = overviewShape(18)

@Composable
private fun overviewShape(radius: Int) = with(LocalSkin.current) {
    if (corner == 26 && cardFill.isEmpty() && settingsFill.isEmpty()) RoundedCornerShape(radius.dp) else cardShape
}

@Composable
private fun Modifier.tileFace(tone: Color, shape: androidx.compose.ui.graphics.Shape, start: Color = tone): Modifier {
    val colors = Dsh.colors
    return if (LocalSkin.current.cardFill.isEmpty()) clip(shape).crystalSurface(colors, tone, start)
        .border(1.dp, tone.copy(if (start == tone) .36f else .28f), shape)
    else clip(shape).background(colors.bgLayer1).border(1.dp, colors.borderL2, shape)
}
private val ease = CubicBezierEasing(.2f, .85f, .3f, 1f)

@Composable
internal fun HeaderSearch(open: Boolean, query: String, hint: Int, motion: Boolean, close: () -> Unit, change: (String) -> Unit) {
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val visible = remember { MutableTransitionState(false) }.apply { targetState = open }
    AnimatedVisibility(visible,
        enter = expandHorizontally(tween(if (motion) 310 else 0, easing = ease), expandFrom = Alignment.End) + fadeIn(tween(if (motion) 180 else 0)),
        exit = shrinkHorizontally(tween(if (motion) 150 else 0), shrinkTowards = Alignment.End) + fadeOut(tween(if (motion) 120 else 0))) {
        SettingsSearch(query, Modifier.focusRequester(requester), close, hint, change)
        LaunchedEffect(open) { if (open) { requester.requestFocus(); keyboard?.show() } }
    }
}

@Composable
internal fun SettingsOverview(back: () -> Unit, content: @Composable (String) -> Unit) {
    val c = LocalSkin.current.settingsPalette(Dsh.colors)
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
            val overscroll = rememberMochiOverscrollEffect()
            Column(Modifier.fillMaxSize().background(c.bgBase).background(Brush.verticalGradient(
                0f to c.kindMessages.copy(if (LocalSkin.current.settingsFill.isNotEmpty()) 0f else if (c.isDark) .055f else .11f), .38f to Color.Transparent))
                .statusBarsPadding().imePadding().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                SettingsTitle(stringResource(R.string.settings), back, scroll, depth = 1,
                    search = if (searching) ({
                        HeaderSearch(true, query, R.string.settings_search_hint, motion, ::close) { query = it.take(160) }
                    }) else null) {
                    TitleSearchButton(R.string.settings_search_hint) { searching = true }
                }
                Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().weight(1f)
                    .verticalScroll(if (query.isBlank()) scroll else results, overscrollEffect = if (motion) overscroll else null)
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp)) {
                    content(query)
                }
            }
        }
    }
}


@Composable
private fun Modifier.homeClick(scale: Float, label: String? = null, onClick: () -> Unit): Modifier {
    val motion = LocalMotion.current
    return clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
        .then(if (motion) Modifier.mochiPressDeform(scale) else Modifier)
}

internal val LocalSettingsDepth = compositionLocalOf { 2 }

@Composable
internal fun SettingsTitle(title: String, back: () -> Unit, scroll: ScrollState,
    depth: Int = LocalSettingsDepth.current, search: (@Composable () -> Unit)? = null,
    actions: @Composable () -> Unit) {
    val c = Dsh.colors
    val motion = rememberHomeMotion()
    Box(Modifier.widthIn(max = 640.dp).fillMaxWidth().heightIn(min = 60.dp), contentAlignment = Alignment.CenterEnd) {
        if (search != null) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp), contentAlignment = Alignment.CenterEnd) { search() }
        } else {
            var actionWidth by remember { mutableIntStateOf(0) }
            val start = 36.dp + 2.5.dp * (depth - 1)
            Box(Modifier.align(Alignment.CenterStart).padding(start = 4.dp)) {
                TitleButton(R.string.back, back, arrow = true) {
                    Row(horizontalArrangement = Arrangement.spacedBy((-19).dp)) {
                        repeat(depth) { DIcon(R.drawable.dsw_chevron_left_outline, size = 24.dp, tint = c.labelSecondary) }
                    }
                }
            }
            Text(title, color = c.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = DshType.xl24.copy(fontWeight = DshType.base16.fontWeight),
                modifier = Modifier.fillMaxWidth().layout { measurable, constraints ->
                    val width = constraints.maxWidth
                    val left = start.roundToPx()
                    val right = width - actionWidth - 8.dp.roundToPx()
                    val text = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = (right - left).coerceAtLeast(0)))
                    layout(width, text.height) {
                        val t = (scroll.value / 92.dp.toPx()).coerceIn(0f, 1f)
                        val fraction = if (motion) t*t*(3-2*t) else if (t > .5f) 1f else 0f
                        val scale = 1f - .25f * fraction
                        val centered = ((width - text.width * scale) / 2).coerceAtMost(right - text.width * scale).coerceAtLeast(left.toFloat())
                        text.placeRelativeWithLayer(left, 0) {
                            transformOrigin = TransformOrigin(0f, .5f)
                            translationX = (centered - left) * fraction
                            scaleX = scale
                            scaleY = scale
                        }
                    }
                })
            Row(Modifier.padding(end = 6.dp).onSizeChanged { actionWidth = it.width },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) { actions() }
        }
    }
}

@Composable
internal fun TitleSearchButton(label: Int, click: () -> Unit) {
    TitleButton(label, click) { DIcon(R.drawable.sugar_line_search, size = 25.dp, tint = Dsh.colors.labelPrimary) }
}

@Composable
private fun TitleButton(label: Int, click: () -> Unit, arrow: Boolean = false, content: @Composable () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val motion = rememberHomeMotion()
    val amount by animateFloatAsState(if (pressed) 1f else 0f,
        if (!motion) snap() else if (pressed) tween(65, easing = ease) else spring(.62f, 540f), label = "settingsPress")
    val description = stringResource(label)
    Box(Modifier.size(48.dp).semantics { contentDescription = description }
        .then(if (focused) Modifier.border(2.dp, Dsh.colors.info, CircleShape) else Modifier)
        .clickable(source, indication = null, role = Role.Button, onClick = click), contentAlignment = Alignment.Center) {
        Box(Modifier.graphicsLayer {
            alpha = 1f - .28f * amount.coerceIn(0f, 1f)
            if (motion && arrow) translationX = -3.dp.toPx() * amount
            if (motion && !arrow) { scaleX = 1f - .12f * amount; scaleY = scaleX }
        }) { content() }
    }
}

internal data class Installation(val linux: Boolean = false, val kit: Boolean = false, val message: Int? = null) : java.io.Serializable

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
    var summary by rememberSaveable { mutableStateOf(Installation(message = R.string.overview_check)) }
    LaunchedEffect(tick, busy, request) {
        if (!busy) summary = withContext(Dispatchers.IO) {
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
    return if (busy) Installation(message = R.string.overview_busy) else summary
}

@Composable
internal fun RuntimeCard(home: HomeViewModel, installed: Installation, vm: SettingsViewModel) {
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
    val displayModel = if (modelName == io.github.jackwener.dsh.core.magpie.UNAVAILABLE_MODEL) "—"
        else modelName.substringAfterLast('/').ifBlank { stringResource(R.string.overview_unknown) }
    var panel by remember { mutableStateOf<RuntimePanelKind?>(null) }
    RuntimePanel(hostLabel, status, displayModel, env, remote != null) { panel = it }
    panel?.let { kind ->
        RuntimeDetails(kind, home, vm, hostLabel, status, env, installed, remote, model, displayModel) { panel = null }
    }
}

internal enum class RuntimePanelKind { Device, State, Model, Environment }

@Composable
private fun RuntimeDetails(kind: RuntimePanelKind, home: HomeViewModel, vm: SettingsViewModel,
    device: String, status: Int, env: String, installed: Installation,
    remote: io.github.jackwener.dsh.feature.conversation.RemoteView?,
    model: io.github.jackwener.dsh.core.session.ResolvedModel, displayModel: String, close: () -> Unit) {
    val c = Dsh.colors
    val choice = model.choice
    val local = remote == null
    val available = local && choice.model != io.github.jackwener.dsh.core.magpie.UNAVAILABLE_MODEL
    val title = when (kind) {
        RuntimePanelKind.Device -> stringResource(R.string.runtime_devices)
        RuntimePanelKind.State -> stringResource(if (local) R.string.runtime_state else R.string.runtime_connection)
        RuntimePanelKind.Model -> displayModel
        RuntimePanelKind.Environment -> stringResource(R.string.overview_env)
    }
    DDialogFrame(close) {
        Text(title, Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp),
            color = c.labelPrimary, style = DshType.base16)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 14.dp)) {
            when (kind) {
                RuntimePanelKind.Device -> {
                    val hosts by home.hosts.collectAsStateWithLifecycle()
                    val options = listOf(null to stringResource(R.string.remote_this_phone)) + hosts.filter { it.workspaceHost }.map { it.id to it.displayName }
                    if (options.size > 1) options.forEach { (id, name) ->
                        val selected = id == remote?.hostId
                        SettingsRow(name, divider = false, onClick = {
                            if (!selected) home.setWorkspace(id)
                            close()
                        }) { if (selected) DIcon(R.drawable.dsw_check_outline, size = 20.dp, tint = c.info) }
                    }
                    if (local) {
                        RuntimeValue(R.string.runtime_model_number, android.os.Build.MODEL)
                        RuntimeValue(R.string.skin_system, "Android " + android.os.Build.VERSION.RELEASE)
                        RuntimeValue(R.string.runtime_arch, android.os.Build.SUPPORTED_ABIS.first())
                    } else RuntimeValue(R.string.runtime_connection, stringResource(status))
                }
                RuntimePanelKind.Model -> {
                    if (available) {
                        val settings by vm.settings.collectAsStateWithLifecycle()
                        val provider = choice.provider ?: vm.deepSeekProvider
                        val protocols = (magpieKeyProtocols() + ("decide" to "System One")).toMap()
                        val endpoints = remember(provider, choice.model) { vm.modelEndpoints(provider, choice.model) }
                        RuntimeValue(R.string.routing_provider, provider.name)
                        for ((key, address) in endpoints.ifEmpty { mapOf("" to "") }) {
                            RuntimeValue(R.string.runtime_protocol, protocols[key] ?: protocols.getValue(""))
                            val url = address.toHttpUrlOrNull()?.let {
                                val host = it.toUri().rawAuthority.substringAfterLast('@')
                                it.scheme + "://" + host + it.encodedPath.trimEnd('/')
                            }
                            RuntimeValue(R.string.runtime_address, url ?: stringResource(R.string.fr_state_missing))
                        }
                        RuntimeValue(R.string.provider_unified_context, Fmt.tokens(choice.contextWindow) + " tokens")
                        val id = provider.modelNames[choice.model] ?: choice.model
                        val limits = provider.limits[choice.model]
                        val vision = limits?.images ?: limits?.detectedImages ?: ModelVision.guess(id).takeIf {
                            it || choice.isDeepSeek || id.substringAfterLast('/').startsWith("deepseek-", true)
                        }
                        val tools = true.takeIf { choice.isDeepSeek || choice.model in provider.verified }
                        val thinking = if (choice.isDeepSeek) true else model.reasoning(settings.reasoningCatalog)?.levels?.isNotEmpty()
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                            RuntimeCapability(R.drawable.sugar_runtime_image, R.string.ms_vision, vision, c.success)
                            RuntimeCapability(ProcessKind.Tool.icon, R.string.ms_tools, tools, c.info)
                            RuntimeCapability(ProcessKind.Thought.icon, R.string.think, thinking, c.warn)
                        }
                    } else RuntimeValue(R.string.runtime_device, device)
                }
                RuntimePanelKind.Environment -> {
                    if (local) {
                        RuntimeValue(R.string.overview_env, env)
                        if (installed.linux) RuntimeValue(R.string.overview_kit, stringResource(installed.message ?: if (installed.kit) R.string.module_installed else R.string.overview_none))
                    } else RuntimeValue(R.string.runtime_connection, stringResource(status))
                }
                RuntimePanelKind.State -> {
                    RuntimeValue(R.string.runtime_device, device)
                    RuntimeValue(if (local) R.string.runtime_engine else R.string.adb_connect, stringResource(status))
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        when {
                            status == R.string.overview_starting -> Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) { Spinner(20.dp, c.info) }
                            remote != null -> {
                                val connected = remote.state is RemoteState.Connected
                                DButton(stringResource(if (connected) R.string.remote_disconnect else R.string.pc_reconnect), {
                                    if (connected) home.disconnectRemote(remote.hostId) else home.connectRemote(remote.hostId)
                                    close()
                                }, Modifier.weight(1f), if (connected) BtnVariant.Danger else BtnVariant.Primary)
                            }
                            status == R.string.engine_ready -> {
                                DButton(stringResource(R.string.restart_engine), { vm.restartEngine(); close() }, Modifier.weight(1f), BtnVariant.Outline)
                                DButton(stringResource(R.string.stop), { vm.stopEngine(); close() }, Modifier.weight(1f), BtnVariant.Danger)
                            }
                            else -> DButton(stringResource(R.string.runtime_start), { vm.startEngine(); close() }, Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RuntimeValue(label: Int, value: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(label), color = Dsh.colors.labelSecondary, style = DshType.s14)
        Text(value, Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End, color = Dsh.colors.labelPrimary, style = DshType.s14)
    }
    HDivider(Modifier.padding(horizontal = 14.dp))
}

@Composable
private fun RuntimeCapability(icon: Int, name: Int, supported: Boolean?, color: Color) {
    val feedback = LocalFeedback.current
    val tint = if (supported == true) color else Dsh.colors.labelSecondary
    val title = stringResource(name)
    val label = stringResource(when (supported) { true -> R.string.runtime_yes; false -> R.string.runtime_no; null -> R.string.runtime_unknown }, title)
    Column(Modifier.widthIn(min = 72.dp).clip(Radius.lg).homeClick(.94f, label) { feedback?.show(label) }
        .padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
            DIcon(icon, size = 24.dp, tint = tint)
            if (supported == false) Canvas(Modifier.size(24.dp)) {
                val start = androidx.compose.ui.geometry.Offset(2.dp.toPx(), 2.dp.toPx())
                drawLine(tint, start, androidx.compose.ui.geometry.Offset(size.width, size.height) - start, 2.dp.toPx(), StrokeCap.Round)
            }
        }
        Text(if (supported == null) label else title, color = Dsh.colors.labelSecondary, style = DshType.xxs12)
    }
}

@Composable
internal fun RuntimePanel(hostLabel: String, status: Int, modelName: String, env: String, remote: Boolean, open: (RuntimePanelKind) -> Unit) = SkinCardContent {
    val homeShape = overviewShape(24)
    val c = Dsh.colors
    val ready = status == R.string.engine_ready || status == R.string.overview_connected
    val tone = when { ready -> c.success; status == R.string.overview_error -> c.error
        status == R.string.overview_starting -> c.info; else -> c.labelSecondary }
    val engineTitle = stringResource(if (remote) R.string.runtime_connection else R.string.runtime_state)
    val sky = Color(0xFF299DD8)
    Column(Modifier.fillMaxWidth().shadow(2.dp, homeShape, ambientColor = sky.copy(.13f), spotColor = sky.copy(.1f))
        .tileFace(sky, homeShape, Color(0xFF72D9E9)).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 56.dp).homeClick(.96f) { open(RuntimePanelKind.Device) },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Image(painterResource(R.drawable.sugar_brand), null, Modifier.size(48.dp))
                Column(Modifier.weight(1f)) {
                    Text("SugarDot", style = DshType.base16, color = c.labelPrimary)
                    Text(hostLabel, style = DshType.xxs12, color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Box(Modifier.heightIn(min = 48.dp).widthIn(max = 138.dp).homeClick(.94f, engineTitle) {
                open(RuntimePanelKind.State)
            }, contentAlignment = Alignment.Center) {
                Row(Modifier.background(tone.copy(.12f), CircleShape).padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    when {
                        ready -> Box(Modifier.size(13.dp).background(tone.copy(.18f), CircleShape).padding(3.dp).background(c.positiveInk, CircleShape))
                        status == R.string.overview_starting -> Spinner(14.dp, tone)
                        status == R.string.overview_error -> DIcon(R.drawable.dsw_warning_triangle_outline, size = 16.dp, tint = tone)
                        else -> StateDot(DotKind.Idle)
                    }
                    Text(stringResource(status), color = if (ready) c.positiveInk else lerp(tone, c.labelPrimary, .28f), style = DshType.xxs12)
                }
            }
        }
        HDivider(Modifier.padding(vertical = 9.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            RuntimeMetric(Modifier.weight(1.55f), R.string.overview_model, modelName) {
                open(RuntimePanelKind.Model)
            }
            RuntimeMetric(Modifier.weight(1f), R.string.overview_env, env) {
                open(RuntimePanelKind.Environment)
            }
        }
    }
}

@Composable
private fun RuntimeMetric(modifier: Modifier, label: Int, value: String, open: () -> Unit) {
    Column(modifier.heightIn(min = 48.dp).homeClick(.96f, onClick = open).padding(horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
        Text(stringResource(label), color = Dsh.colors.labelSecondary, style = DshType.xxs12)
        Text(value, color = Dsh.colors.labelPrimary, style = DshType.s14, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal fun DshColors.categoryInk(tone: Color): Color = if (isDark) lerp(tone, labelPrimary, .22f) else when (tone) {
    kindMessages -> Color(0xFF2058BB)
    kindTools -> Color(0xFF6842B5)
    success -> positiveInk
    amber -> Color(0xFF984708)
    else -> labelSecondary
}

private data class Tile(val section: SettingsSection, val glyph: CrystalGlyph, val slot: String, val status: String)

@Composable
internal fun CoreTiles(provider: String = "—", usage: String = "—", extensions: String = "—", permissions: String = "—",
                       open: ((SettingsSection) -> Unit)?) = SkinCardContent {
    val c = Dsh.colors
    val tiles = listOf(
        Tile(SettingsSection.Model, CrystalGlyph.Layers, "model", provider),
        Tile(SettingsSection.Usage, CrystalGlyph.Usage, "usage", usage),
        Tile(SettingsSection.Extensions, CrystalGlyph.Modules, "extensions", extensions),
        Tile(SettingsSection.Phone, CrystalGlyph.Shield, "permissions", permissions),
    )
    val single = LocalConfiguration.current.screenWidthDp < 320 || LocalDensity.current.fontScale > 1.35f
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (pair in tiles.chunked(if (single) 1 else 2)) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for ((section, glyph, slot, status) in pair) {
                    val action = if (open != null) Modifier.homeClick(.96f) { open(section) } else Modifier
                    Column(Modifier.weight(1f).fillMaxHeight().then(action).tileFace(glyph.accent, card)
                        .padding(horizontal = 14.dp, vertical = if (open == null) 8.dp else 12.dp)) {
                        SkinIcon(slot, if (section == SettingsSection.Phone) R.drawable.dsw_shield_outline else section.icon,
                            if (open == null) 24.dp else 32.dp, c.labelPrimary, crystal = glyph)
                        Spacer(Modifier.height(if (open == null) 4.dp else 9.dp))
                        Text(stringResource(if (section == SettingsSection.Phone) R.string.overview_access else section.label),
                            color = c.labelPrimary, style = DshType.s14)
                        if (open != null) {
                            Spacer(Modifier.height(2.dp))
                            Text(status, style = DshType.xxs12, color = c.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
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
internal fun OverviewGroup(content: @Composable ColumnScope.() -> Unit) = SkinCardContent {
    Column(Modifier.fillMaxWidth().clip(card).background(Dsh.colors.bgLayer1)
        .border(1.dp, Dsh.colors.borderL2, card), content = content)
}

@Composable
internal fun OverviewRow(title: String, icon: Int, click: (() -> Unit)?, arrow: Boolean = true,
    stackTrailing: Boolean = false, trailing: @Composable () -> Unit = {}) {
    val c = Dsh.colors
    val tone = when (icon) {
        R.drawable.sugar_palette, R.drawable.dsw_skill_outline, R.drawable.dsw_context_injection_outline -> c.kindTools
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
    val isTheme = icon == R.drawable.sugar_palette
    val backdrop = if (isTheme && LocalSkin.current.cardFill.isEmpty()) Modifier.themeLandscape(c, LocalMotion.current) else Modifier
    Row(Modifier.fillMaxWidth().heightIn(min = if (home) 58.dp else 52.dp).then(action).then(backdrop)
        .padding(horizontal = 12.dp, vertical = if (click == null) 2.dp else 8.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(29.dp), contentAlignment = Alignment.Center) {
            SkinIcon(if (isTheme) "theme" else null, overviewIcon(icon), 22.dp, c.categoryInk(tone))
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
internal fun rememberSettingHint(): (String) -> Unit {
    val host = rememberFeedback()
    return { host.show(it) }
}

@Composable
internal fun BusySwitch(steer: Boolean, change: (Boolean) -> Unit) {
    val feedback = rememberFeedback()
    val labels = listOf(stringResource(R.string.busy_queue_short), stringResource(R.string.busy_steer_short))
    val hint = stringResource(if (steer) R.string.busy_steer_hint else R.string.busy_queue_hint)
    var requested by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(steer) {
        if (requested == steer) feedback.show(hint)
        requested = null
    }
    val large = LocalDensity.current.fontScale > 1.22f || !isZh() || LocalConfiguration.current.screenWidthDp < 335
    @Composable fun Control(modifier: Modifier) {
        ChoiceStrip(labels, if (steer) 1 else 0, modifier, compact = true, motion = LocalMotion.current,
            artwork = ChoiceArtwork.Reply) { index ->
            val next = index == 1
            if (next != steer) {
                requested = next
                change(next)
            }
        }
    }
    OverviewRow(stringResource(R.string.busy_send_short), R.drawable.dsw_send_outline, null, arrow = false) {
        if (!large) Control(Modifier.width(CompactChoiceWidth))
    }
    if (large) Control(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp))
}
