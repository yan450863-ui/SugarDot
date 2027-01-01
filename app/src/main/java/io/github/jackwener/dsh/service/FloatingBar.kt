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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.feature.quick.QuickDraft

@Composable
private fun StatusMark(label: Int) {
    val working = label == R.string.float_think || label == R.string.float_reply ||
        label == R.string.float_execute || label == R.string.float_control
    val opacity = if (working) rememberInfiniteTransition(label = "working").animateFloat(
        1f, .52f, infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "pulse").value else 1f
    Box(Modifier.alpha(opacity)) { SugarMark(22.dp) }
}

@Composable
private fun StatusLabel(label: Int) {
    AnimatedContent(label, label = "status") { value ->
        val ink = when (value) {
            R.string.float_question, R.string.float_approval, R.string.float_access, R.string.float_takeover -> Color(0xFFFFC26B)
            R.string.float_fail -> Color(0xFFFF8989)
            else -> Color.White
        }
        Text(stringResource(value), color = ink, style = DshType.xs13m, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun FloatingPill(island: Boolean, label: Int, onOpen: () -> Unit) {
    if (!island) {
        Text(stringResource(label), Modifier.background(Color(0x880E1219), CircleShape).padding(horizontal = 10.dp, vertical = 5.dp),
            color = Color.White, style = DshType.xxs12, maxLines = 1)
        return
    }
    Box(Modifier.heightIn(min = 44.dp).pressable(onOpen, CircleShape), contentAlignment = Alignment.Center) {
        Row(Modifier.background(Color.Black, CircleShape).animateContentSize().padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            StatusMark(label)
            Spacer(Modifier.width(36.dp))
            StatusLabel(label)
        }
    }
}

@Composable
internal fun FloatingBar(
    draft: QuickDraft, label: Int, action: FloatAction?, canSend: Boolean,
    island: Boolean, right: Boolean, anchorY: Dp,
    onClose: () -> Unit, onJump: () -> Unit, onAction: (FloatAction) -> Unit,
    onCapture: () -> Unit, onSend: () -> Unit,
) {
    val shape = RoundedCornerShape(26.dp)
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, spring(.82f, 550f)) }
    val align = when { island -> Alignment.TopCenter; right -> Alignment.TopEnd; else -> Alignment.TopStart }
    BoxWithConstraints(Modifier.fillMaxSize().imePadding().clickable(remember { MutableInteractionSource() }, null, onClick = onClose)
        .padding(horizontal = 8.dp), contentAlignment = align) {
        val y = anchorY.coerceIn(0.dp, (maxHeight - 120.dp).coerceAtLeast(0.dp))
        Column(Modifier.padding(top = y).widthIn(max = 344.dp).fillMaxWidth().graphicsLayer {
            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(if (island) .5f else if (right) 1f else 0f, 0f)
            scaleX = .5f + progress.value * .5f
            scaleY = .45f + progress.value * .55f
            alpha = progress.value.coerceIn(0f, 1f)
        }.clip(shape).background(Color.Black).animateContentSize().padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).height(46.dp).pressable(onClose, CircleShape,
                    onClickLabel = stringResource(R.string.user_msg_collapse)).padding(start = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusMark(label)
                    StatusLabel(if (draft.busy) R.string.float_busy else label)
                    DIcon(R.drawable.dsw_chevron_up_outline, size = 14.dp, tint = Color.LightGray)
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
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val image = draft.composer.images.firstOrNull()
                IconBtn(R.drawable.sugar_camera, onCapture, iconSize = 22.dp, tint = Color.White, enabled = !draft.busy,
                    contentDescription = stringResource(if (image == null) R.string.quick_draft_ask_screen else R.string.quick_draft_reshoot))
                if (image != null) {
                    Image(image.thumb.asImageBitmap(), stringResource(R.string.quick_draft_image_preview),
                        Modifier.size(34.dp, 44.dp).clip(Radius.sm).background(NightSugar.bgModule))
                    IconBtn(R.drawable.dsw_close_outline, { draft.removeImage(image) }, size = 32.dp, tint = Color.White,
                        enabled = !draft.busy, contentDescription = stringResource(R.string.remove_attachment))
                }
                CompositionLocalProvider(LocalDshColors provides NightSugar) {
                    DInput(draft.composer.text, { draft.composer.text = it }, Modifier.weight(1f),
                        placeholder = stringResource(if (image == null) R.string.send_message else R.string.quick_draft_question),
                        enabled = !draft.busy, trailing = {
                            IconBtn(R.drawable.sugar_send_arrow, onSend, tint = Color.White, iconSize = 20.dp,
                                enabled = canSend && !draft.busy && draft.composer.text.isNotBlank(),
                                contentDescription = stringResource(R.string.quick_draft_send))
                        })
                }
            }
        }
    }
}
