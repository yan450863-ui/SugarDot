package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.core.*
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.remote.RemoteHost
import io.github.jackwener.dsh.core.remote.RemoteState
import io.github.jackwener.dsh.feature.settings.*

internal class DrawerLayer {
    var searching by mutableStateOf(false)
    var workspace by mutableStateOf(false)
    fun dismiss(): Boolean {
        if (!searching && !workspace) return false
        searching = false
        workspace = false
        return true
    }
}

// In landscape the IME can leave less height than the two header rows alone.
// Pan the existing content up, keeping the query in view without recreating the list.
internal fun Modifier.searchViewport() = clipToBounds().layout { measurable, constraints ->
    val visible = constraints.maxHeight
    val inset = (284.dp.roundToPx() - visible).coerceIn(0, 134.dp.roundToPx())
    val height = maxOf(visible + inset, 284.dp.roundToPx())
    val child = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
    layout(child.width, visible) { child.place(0, -inset) }
}

internal class SearchBounds {
    var icon = 0f
    var field = Rect.Zero
    var results = Rect.Zero
    var parent = Rect.Zero
}

// Consume the first outside gesture before any underlying action can receive it.
internal fun Modifier.guardSearch(layer: DrawerLayer, hit: SearchBounds, results: Boolean) =
    onGloballyPositioned { hit.parent = it.boundsInRoot() }.pointerInput(layer, results) {
        awaitEachGesture {
            val down = awaitFirstDown(false, PointerEventPass.Initial)
            val point = down.position + hit.parent.topLeft
            if (layer.searching && !hit.field.contains(point) && !(results && hit.results.contains(point))) {
                down.consume()
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
                layer.dismiss()
            }
        }
    }

@Composable
internal fun DrawerSearch(open: Boolean, motion: Boolean, query: String, change: (String) -> Unit,
    focus: FocusRequester, focused: (Boolean) -> Unit, hit: SearchBounds, controls: @Composable () -> Unit) {
    val c = Dsh.colors
    val keyboard = LocalSoftwareKeyboardController.current
    val progress by animateFloatAsState(if (open) 1f else 0f, tween(if (motion) 320 else 0), label = "drawer search")
    Box(Modifier.fillMaxWidth().height(48.dp).onGloballyPositioned { hit.field = it.boundsInRoot() }) {
        Box(Modifier.alpha((1f - progress * 2f).coerceAtLeast(0f))
            .then(if (open) Modifier.clearAndSetSemantics {} else Modifier)) { controls() }
        if (open || progress > 0f) {
            val label = stringResource(R.string.search_sessions)
            Box(Modifier.fillMaxSize().drawWithContent {
                val origin = (hit.icon - hit.field.left).coerceIn(0f, size.width)
                val left = (origin - 21.dp.toPx()).coerceAtLeast(0f) * (1f - progress)
                val right = size.width - (size.width - origin - 21.dp.toPx()).coerceAtLeast(0f) * (1f - progress)
                val path = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(
                    Rect(left, 2.dp.toPx(), right, size.height - 2.dp.toPx()), androidx.compose.ui.geometry.CornerRadius(16.dp.toPx()))) }
                clipPath(path) { this@drawWithContent.drawContent() }
            }.background(c.floating).clickable(interactionSource = null, indication = null) {
                if (open) focus.requestFocus()
            }, contentAlignment = Alignment.CenterStart) {
                DIcon(R.drawable.dsw_search_outline, Modifier.padding(start = 13.dp).graphicsLayer {
                    translationX = (hit.icon - hit.field.left - 22.dp.toPx()) * (1f - progress)
                }, size = 18.dp, tint = c.brandPrimary)
                Row(Modifier.fillMaxSize().padding(start = 42.dp).alpha(((progress - .38f) / .62f).coerceIn(0f, 1f)),
                    verticalAlignment = Alignment.CenterVertically) {
                    BasicTextField(query, change, Modifier.weight(1f).focusRequester(focus).onFocusChanged { focused(it.isFocused) }
                        .semantics { contentDescription = label }, enabled = open, singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                        cursorBrush = SolidColor(c.brandPrimary), textStyle = DshType.s14.copy(color = c.labelPrimary),
                        decorationBox = { input ->
                            Box { if (query.isEmpty()) Text(label, style = DshType.s14, color = c.labelTertiary); input() }
                        })
                    if (query.isNotEmpty()) IconBtn(R.drawable.dsw_close_outline, { change(""); focus.requestFocus() },
                        size = 48.dp, contentDescription = stringResource(R.string.sidebar_clear))
                }
            }
        }
    }
}

@Composable
internal fun DrawerWorkspace(layer: DrawerLayer, motion: Boolean, selected: String?, hosts: List<RemoteHost>,
    states: Map<String, RemoteState>, switch: (String?) -> Unit, disconnect: (String) -> Unit) {
    val open = layer.workspace
    val progress by animateFloatAsState(if (open) 1f else 0f, tween(if (!motion) 0 else if (open) 400 else 240), label = "workspace")
    if (!open && progress == 0f) return
    var manage by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<String?>(null) }
    var tall by remember { mutableStateOf(false) }
    LaunchedEffect(open) { if (open) { manage = false; editing = null; tall = false } }
    fun back() { if (editing != null) editing = null else manage = false }
    androidx.activity.compose.BackHandler(open && manage) { back() }
    val workspaceScroll = rememberScrollState()
    val managementScroll = rememberScrollState()
    val c = Dsh.colors
    fun finish(action: () -> Unit) { if (layer.workspace) { layer.dismiss(); action() } }
    val fraction by animateFloatAsState(if (tall) .82f else .60f, tween(if (motion) 340 else 0), label = "sheet height")
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .12f * progress))
            .clickable(interactionSource = null, indication = null, onClickLabel = stringResource(R.string.close)) { layer.dismiss() })
        val height = maxHeight * fraction
        Column(Modifier.fillMaxWidth().height(height).graphicsLayer {
            translationY = size.height * (1f - progress)
            transformOrigin = TransformOrigin(.5f, 1f)
            rotationX = (1f - progress) * 7f
            cameraDistance = density * 28f
        }.clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)).background(c.bgLayer2)
            .pointerInput(Unit) { detectTapGestures { } }.navigationBarsPadding().padding(horizontal = 10.dp)) {
            val expanded = tall
            Box(Modifier.fillMaxWidth().height(28.dp).pointerInput(expanded) {
                var distance = 0f
                detectVerticalDragGestures(onDragStart = { distance = 0f }, onDragEnd = {
                    if (distance < -18.dp.toPx()) tall = true
                    if (distance > 18.dp.toPx()) {
                        if (expanded) tall = false else layer.dismiss()
                    }
                }) { change, delta -> change.consume(); distance += delta }
            }.clickable(onClickLabel = stringResource(if (expanded) R.string.magpie_collapse else R.string.magpie_expand)) {
                tall = !expanded
            }, contentAlignment = Alignment.Center) {
                Box(Modifier.width(38.dp).height(4.dp).background(c.labelTertiary.copy(alpha = .5f), CircleShape))
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (manage) IconBtn(R.drawable.dsw_chevron_right_outline, ::back, Modifier.rotate(180f),
                    size = 44.dp, contentDescription = stringResource(R.string.back))
                Text(stringResource(when {
                    editing == "" -> R.string.remote_add
                    editing != null -> R.string.remote_host_settings
                    manage -> R.string.sidebar_manage
                    else -> R.string.remote_workspace
                }),
                    Modifier.weight(1f).padding(start = 8.dp), style = DshType.s14m, color = c.labelPrimary)
                IconBtn(R.drawable.dsw_chevron_down_outline, { layer.dismiss() }, size = 44.dp,
                    contentDescription = stringResource(R.string.close))
            }
            Crossfade(editing, Modifier.weight(1f).fillMaxWidth(), tween(if (motion) 180 else 0), label = "workspace settings") { id ->
                if (id != null) {
                    SettingsTheme {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
                            RemoteHostPage(hiltViewModel(), id.ifEmpty { null }, onDone = { editing = null }, inWorkspace = true)
                        }
                    }
                    return@Crossfade
                }
                Column(Modifier.fillMaxSize().verticalScroll(if (manage) managementScroll else workspaceScroll).padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (manage) {
                        val vm = hiltViewModel<RemoteViewModel>()
                        val ordered = hosts.sortedBy { when (states[it.id]) {
                            is RemoteState.Connected -> 0
                            RemoteState.Connecting -> 1
                            else -> 2
                        } }
                        ordered.forEach { host -> key(host.id) {
                            val state = states[host.id] ?: RemoteState.Idle
                            val settings = { editing = host.id }
                            val detail = when {
                                !host.desktopBridge -> null
                                !vm.hasSecret(host, RemoteHost.Secret.Relay) -> R.string.device_unregistered
                                state is RemoteState.Connected -> if (state.relayed) R.string.device_relay else R.string.device_lan
                                else -> null
                            }
                            val status = remoteStateText(state) + if (detail == null) "" else " · " + stringResource(detail)
                            Box(Modifier.fillMaxWidth().background(c.sidebar, Radius.md)) {
                                MenuItem(host.displayName, settings, host.remoteIcon, status, trailing = {
                                    IconBtn(R.drawable.dsw_settings_outline, settings, size = 48.dp, iconSize = 19.dp,
                                        contentDescription = host.displayName + " · " + stringResource(R.string.remote_host_settings))
                                })
                            }
                        } }
                        ConnectComputer(vm, { editing = "" }) { hostId -> finish { switch(hostId) } }
                        return@Column
                    }
                    Box(Modifier.fillMaxWidth().background(if (selected == null) c.selectedFill else c.sidebar, Radius.md)) {
                        MenuItem(stringResource(R.string.remote_this_phone), { finish { switch(null) } },
                            R.drawable.sugar_tetrahedron, stringResource(R.string.remote_this_phone_desc), selected = selected == null)
                    }
                    hosts.forEach { host -> key(host.id) {
                        val state = states[host.id] ?: RemoteState.Idle
                        Column(Modifier.fillMaxWidth().background(if (selected == host.id) c.selectedFill else c.sidebar, Radius.md)) {
                            val toggle = host.primaryAction(state, selected)
                            MenuItem(host.displayName, {
                                if (toggle != null) finish { disconnect(host.id) }
                                else finish { switch(host.id) }
                            }, host.remoteIcon, host.remoteSummary(state), selected = selected == host.id,
                                trailing = {
                                    if (toggle != null) Text(stringResource(toggle), style = DshType.xs13, color = c.link)
                                    else RemoteStateDot(state)
                                })
                        }
                    } }
                }
            }
            if (!manage) {
                MenuDivider()
                MenuItem(stringResource(R.string.sidebar_manage), { manage = true }, R.drawable.dsw_settings_outline)
            }
        }
    }
}
