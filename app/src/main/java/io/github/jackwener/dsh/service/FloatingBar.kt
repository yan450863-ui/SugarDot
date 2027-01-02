package io.github.jackwener.dsh.service

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.SessionEntity
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.feature.quick.ScreenDraftActions
import io.github.jackwener.dsh.feature.quick.QuickDraft

@Composable
private fun StatusMark(label: Int, modifier: Modifier = Modifier) {
    val working = label == R.string.float_think || label == R.string.float_reply ||
        label == R.string.float_execute || label == R.string.float_control
    val opacity = if (working) rememberInfiniteTransition(label = "working").animateFloat(
        1f, .52f, infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "pulse").value else 1f
    Box(modifier.alpha(opacity)) { SugarMark(22.dp) }
}

@Composable
private fun StatusDot(label: Int) {
    StateDot(when (label) {
        R.string.float_question, R.string.float_approval, R.string.float_access,
        R.string.float_takeover, R.string.sidebar_paused -> DotKind.Warn
        R.string.float_fail, R.string.float_error -> DotKind.Error
        R.string.float_done, R.string.float_idle -> DotKind.Done
        R.string.float_stop -> DotKind.Idle
        else -> DotKind.Info
    })
}

@Composable
private fun StatusLabel(label: Int, showDot: Boolean = true) {
    AnimatedContent(label, contentAlignment = Alignment.Center, label = "status") { value ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(value), Modifier.weight(1f, fill = false), color = Color.White,
                style = DshType.xxs12, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (showDot) StatusDot(value)
        }
    }
}

@Composable
private fun BarArrow(open: Boolean) {
    val angle by animateFloatAsState(if (open) 90f else 0f, label = "arrow")
    DIcon(R.drawable.dsw_chevron_right_outline, modifier = Modifier.rotate(angle), size = 14.dp, tint = Color.LightGray)
}

@Composable
internal fun FloatingPill(island: Boolean, label: Int, cameraHeight: Dp?, onOpen: () -> Unit) {
    if (!island) {
        Text(stringResource(label), Modifier.background(Color(0x880E1219), CircleShape).padding(horizontal = 10.dp, vertical = 5.dp),
            color = Color.White, style = DshType.xxs12, maxLines = 1)
        return
    }
    val atCamera = cameraHeight != null
    // The taller touch target must not clip the capsule's semicircular ends.
    Box(Modifier.heightIn(min = 44.dp).pressable(onOpen, RectangleShape),
        contentAlignment = if (atCamera) Alignment.TopCenter else Alignment.Center) {
        val body = if (cameraHeight != null) Modifier.height(cameraHeight).padding(horizontal = 10.dp)
            else Modifier.animateContentSize().padding(horizontal = 12.dp, vertical = 6.dp)
        Row(Modifier.background(Color.Black, CircleShape).then(body),
            verticalAlignment = Alignment.CenterVertically) {
            val side = if (atCamera) Modifier.width(52.dp) else Modifier
            Row(side, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                StatusMark(label, if (atCamera) Modifier.offset(y = (-1.5).dp) else Modifier)
                if (atCamera) StatusDot(label)
            }
            Spacer(Modifier.width(if (atCamera) 36.dp else 12.dp))
            Box(side, contentAlignment = Alignment.Center) { StatusLabel(label, showDot = !atCamera) }
        }
    }
}

@Composable
internal fun FloatingBar(
    draft: QuickDraft, rows: List<SessionEntity>, label: Int, action: FloatAction?, canSend: Boolean,
    island: Boolean, right: Boolean, anchorY: Dp,
    onClose: () -> Unit, onSelect: (String?) -> Unit, onJump: () -> Unit, onAction: (FloatAction) -> Unit,
    onCapture: (String?) -> Unit, onSend: () -> Unit, onLive: () -> Unit,
) {
    var choosing by remember { mutableStateOf(false) }
    var tools by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val fallback = stringResource(R.string.quick_draft_new_chat)
    val title = rows.firstOrNull { it.id == draft.target }?.title.orEmpty().ifBlank { fallback }
    val shape = RoundedCornerShape(26.dp)
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, spring(.82f, 550f)) }
    val align = when { island -> Alignment.TopCenter; right -> Alignment.TopEnd; else -> Alignment.TopStart }
    BoxWithConstraints(Modifier.fillMaxSize().imePadding().clickable(remember { MutableInteractionSource() }, null, onClick = onClose)
        .padding(horizontal = 8.dp), contentAlignment = align) {
        val height = when { choosing -> 310.dp; tools -> 184.dp; else -> 120.dp }
        val y = anchorY.coerceIn(0.dp, (maxHeight - height).coerceAtLeast(0.dp))
        Column(Modifier.padding(top = y).widthIn(max = 344.dp).fillMaxWidth().graphicsLayer {
            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(if (island) .5f else if (right) 1f else 0f, 0f)
            scaleX = .5f + progress.value * .5f
            scaleY = .45f + progress.value * .55f
            alpha = progress.value.coerceIn(0f, 1f)
        }.clip(shape).background(Color.Black).animateContentSize().padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).height(46.dp).pressable({
                    manager.clearFocus()
                    choosing = !choosing
                    tools = false
                }, CircleShape, !draft.busy).padding(start = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusMark(label)
                    Text(title, Modifier.weight(1f, fill = false).widthIn(max = 100.dp),
                        color = Color.White, style = DshType.xxs12m,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    BarArrow(choosing)
                }
                Box(Modifier.height(46.dp).pressable(onClose, CircleShape,
                    onClickLabel = stringResource(R.string.user_msg_collapse)).padding(horizontal = 4.dp).widthIn(max = 80.dp),
                    contentAlignment = Alignment.Center) {
                    StatusLabel(if (draft.busy) R.string.float_busy else label)
                }
                if (action != null) Crossfade(action, label = "task") { current ->
                    val pause = current == FloatAction.Pause
                    IconBtn(if (pause) R.drawable.dsw_pause_outline else R.drawable.dsw_play_outline,
                        { onAction(current) }, enabled = !draft.busy, tint = Color.White, iconSize = 20.dp,
                        contentDescription = stringResource(if (pause) R.string.pg_pause else R.string.task_continue))
                }
                IconBtn(R.drawable.dsw_right_up_outline, onJump, tint = Color.White, iconSize = 20.dp,
                    contentDescription = stringResource(R.string.open_in_app))
            }
            CompositionLocalProvider(LocalDshColors provides NightSugar) {
                if (choosing) {
                    MenuItem(stringResource(R.string.float_new_chat), { onSelect(null); choosing = false },
                        icon = R.drawable.dsw_new_chat_outline)
                    LazyColumn(Modifier.heightIn(max = 208.dp)) {
                        items(rows.filter { !it.archived && it.hostId == null }, key = { it.id }) { row ->
                            MenuItem(row.title.ifBlank { fallback }, { onSelect(row.id); choosing = false },
                                selected = row.id == draft.target)
                        }
                    }
                    return@CompositionLocalProvider
                }
                Row(Modifier.fillMaxWidth().padding(end = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    val image = draft.composer.images.firstOrNull()
                    IconBtn(R.drawable.sugar_screenshot, {
                        manager.clearFocus()
                        tools = !tools
                    }, iconSize = 19.dp, tint = if (tools) NightSugar.selectionAccent else Color.White,
                        enabled = !draft.busy, contentDescription = stringResource(R.string.screenshot))
                    if (image != null) {
                        Image(image.thumb.asImageBitmap(), stringResource(R.string.quick_draft_image_preview),
                            Modifier.size(34.dp, 44.dp).clip(Radius.sm).background(NightSugar.bgModule))
                        IconBtn(R.drawable.dsw_close_outline, { draft.removeImage(image) }, size = 32.dp, tint = Color.White,
                            enabled = !draft.busy, contentDescription = stringResource(R.string.remove_attachment))
                    }
                    val text = draft.composer.text
                    BasicTextField(text, { draft.composer.text = it }, Modifier.weight(1f).focusRequester(focus),
                        enabled = !draft.busy, singleLine = true, textStyle = DshType.xs13.copy(color = NightSugar.labelPrimary),
                        cursorBrush = SolidColor(NightSugar.business), decorationBox = { inner ->
                            Row(Modifier.background(NightSugar.bgModule, CircleShape).heightIn(min = 38.dp)
                                .padding(start = 14.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.weight(1f).padding(vertical = 4.dp)) {
                                    if (text.isEmpty()) Text(
                                        stringResource(if (image == null) R.string.send_message else R.string.quick_draft_question),
                                        style = DshType.xs13, color = NightSugar.labelCaption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    inner()
                                }
                                val voice = !draft.hasContent
                                Crossfade(voice, animationSpec = tween(130), label = "voice") { mic ->
                                    IconBtn(if (mic) R.drawable.sugar_mic else R.drawable.sugar_send_arrow,
                                        if (mic) onLive else onSend, size = 34.dp, iconSize = 17.dp, tint = Color.White,
                                        enabled = mic == voice && !draft.busy && (mic || canSend && text.isNotBlank()),
                                        contentDescription = stringResource(if (mic) R.string.dive_start else R.string.quick_draft_send))
                                }
                            }
                        })
                }
                if (tools) ScreenDraftActions(onAsk = {
                    tools = false
                    focus.requestFocus()
                    keyboard?.show()
                }) { prompt ->
                    tools = false
                    onCapture(prompt)
                }
            }
        }
    }
}
