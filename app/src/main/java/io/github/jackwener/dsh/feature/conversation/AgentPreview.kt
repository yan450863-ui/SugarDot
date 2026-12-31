package io.github.jackwener.dsh.feature.conversation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.DisposableEffect
import android.graphics.PointF
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.hairline
import io.github.jackwener.dsh.core.designsystem.pressable
import kotlinx.coroutines.delay

/** Live frames of the agent screen (~2 per second) while the screen is started. */
@Composable
private fun rememberAgentFrame(vm: HomeViewModel, displayId: Int, maxWidth: Int): Pair<ImageBitmap?, Boolean> {
    val owner = LocalLifecycleOwner.current
    return key(vm, displayId, maxWidth, owner) {
        val frame by produceState<Pair<ImageBitmap?, Boolean>>(null to true) {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var misses = 0
                try {
                    while (true) {
                        val next = vm.agentFrame(displayId, maxWidth)
                        misses = if (next != null) 0 else (misses + 1).coerceAtMost(3)
                        // Always clear a previous image on a failed, black or no-longer-owned frame.
                        value = next to (next == null && misses < 3)
                        delay(if (misses >= 3) 1_500 else 500)
                    }
                } finally { value = null to true }
            }
        }
        frame
    }
}


@Composable
fun AgentPreview(vm: HomeViewModel, displayId: Int) {
    val c = Dsh.colors
    var open by remember(displayId) { mutableStateOf(false) }
    val (frame, waiting) = rememberAgentFrame(vm, displayId, FULL_WIDTH)
    var busy by remember(displayId) { mutableStateOf(false) }
    val animation = Modifier.animateContentSize()
    val viewerHeight = (LocalConfiguration.current.screenHeightDp * .46f).coerceIn(120f, 460f).dp
    var control by remember(displayId) { mutableStateOf(false) }
    val session = remember(displayId) { vm.id }
    fun finish() {
        if (control) vm.previewControl(session, displayId, false)
        control = false
    }
    DisposableEffect(displayId) { onDispose { finish() } }
    BackHandler(open) { if (control) finish() else open = false }
    Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth().clip(Radius.md)
        .background(c.bgModule).then(animation).padding(8.dp)) {
        if (open) {
            val area = Modifier.fillMaxWidth().height(viewerHeight)
            if (!control || frame == null) ReadOnlyAgentImage(frame, waiting, area)
            else Image(frame, stringResource(R.string.agent_preview_control), area.pointerInput(displayId, frame.width, frame.height, busy) {
                if (busy) return@pointerInput
                val scale = minOf(size.width.toFloat() / frame.width, size.height.toFloat() / frame.height)
                val w = frame.width * scale
                val h = frame.height * scale
                fun point(pos: Offset) = PointF((pos.x - (size.width - w) / 2) / w, (pos.y - (size.height - h) / 2) / h)
                awaitEachGesture {
                    val first = awaitFirstDown()
                    val start = point(first.position)
                    if (start.x !in 0f..1f || start.y !in 0f..1f) return@awaitEachGesture
                    first.consume()
                    while (true) {
                        val last = awaitPointerEvent().changes.singleOrNull() ?: return@awaitEachGesture
                        if (last.isConsumed || last.id != first.id) return@awaitEachGesture
                        last.consume()
                        if (last.pressed) continue
                        val elapsed = (last.uptimeMillis - first.uptimeMillis).toInt()
                        val tap = (last.position - first.position).getDistance() < viewConfiguration.touchSlop
                        val ms = if (tap && elapsed < viewConfiguration.longPressTimeoutMillis) 0 else elapsed.coerceIn(50, 3000)
                        busy = true
                        vm.previewTouch(displayId, start, if (tap) start else point(last.position), ms) { ok ->
                            busy = false
                            if (!ok) finish()
                        }
                        break
                    }
                }
            }, contentScale = ContentScale.Fit)
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                DButton(stringResource(if (control) R.string.agent_preview_finish else R.string.agent_preview_control), {
                    if (control) finish() else control = vm.previewControl(session, displayId, true)
                }, enabled = !busy && (control || frame != null), variant = BtnVariant.Outline)
                if (!control) DButton(stringResource(R.string.agent_preview_close), { open = false }, variant = BtnVariant.Outline)
                if (!control) DButton(stringResource(R.string.agent_preview_take_over), {
                    busy = true
                    vm.takeOverAgentScreen { ok -> busy = false; if (ok) open = false }
                }, enabled = !busy)
            }
        } else Row(Modifier.fillMaxWidth().pressable({ open = true }, Radius.sm), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.height(56.dp).aspectRatio(frame?.let { it.width.toFloat() / it.height } ?: .46f)
                .clip(Radius.sm).background(c.bgBase).hairline(Radius.sm, c.borderL2), contentAlignment = Alignment.Center) {
                if (frame != null) Image(frame, null, contentScale = ContentScale.Fit) else if (waiting) Spinner()
            }
            Spacer(Modifier.width(10.dp))
            Box(Modifier.size(7.dp).background(c.brandPrimary, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(if (frame != null || waiting) R.string.agent_preview_working else R.string.agent_preview_unavailable),
                style = DshType.xs13m, color = c.labelPrimary)
        }
    }
}

@Composable
private fun ReadOnlyAgentImage(frame: ImageBitmap?, waiting: Boolean, modifier: Modifier) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val transform = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 5f)
        val maxX = viewport.width * (scale - 1) / 2
        val maxY = viewport.height * (scale - 1) / 2
        offset = Offset((offset.x + pan.x).coerceIn(-maxX, maxX), (offset.y + pan.y).coerceIn(-maxY, maxY))
    }
    Box(modifier.clip(Radius.sm).background(Dsh.colors.bgBase).onSizeChanged { viewport = it }
        .transformable(transform), contentAlignment = Alignment.Center) {
        if (frame == null) {
            if (waiting) Spinner() else Text(stringResource(R.string.agent_preview_unavailable),
                style = DshType.xs13m, color = Dsh.colors.labelPrimary)
        } else Image(frame, null,
            Modifier.matchParentSize().graphicsLayer {
                scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
            }, contentScale = ContentScale.Fit)
    }
}

private const val FULL_WIDTH = 720
