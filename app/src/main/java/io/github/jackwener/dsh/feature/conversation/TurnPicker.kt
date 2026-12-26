package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.IconBtn
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

internal class TurnPickerState {
    private var distance = 0f
    var visible by mutableStateOf(false)
    fun onMove(delta: Float, threshold: Float) {
        distance += delta
        if (abs(distance) >= threshold) visible = true
    }
    fun resetDistance() { distance = 0f }
}

@Composable
internal fun TurnPicker(state: TurnPickerState, list: LazyListState, rows: List<ConversationRow>,
    lineage: Boolean, modifier: Modifier, jump: (Int) -> Unit) {
    var preview by remember(state) { mutableStateOf<Int?>(null) }
    var held by remember(state) { mutableStateOf(false) }
    var position by remember(state) { mutableFloatStateOf(0f) }
    val haptic = LocalHapticFeedback.current
    val scrolling = list.isScrollInProgress
    LaunchedEffect(state.visible, scrolling, held) {
        if (!scrolling && !held) {
            state.resetDistance()
            delay(1800)
            state.visible = false
        }
    }
    AnimatedVisibility(state.visible, modifier.padding(end = 10.dp), enter = fadeIn(), exit = fadeOut()) {
        // Expanded tools, multiline answers and the optional lineage header do not count as turns.
        val starts = remember(rows, lineage) {
            rows.indices.filter { i -> i == 0 || rows[i - 1].turn.key != rows[i].turn.key }
                .map { it + if (lineage) 1 else 0 }
        }
        if (starts.size < 2) return@AnimatedVisibility
        val current by remember(list, starts) { derivedStateOf {
            val result = starts.binarySearch(list.firstVisibleItemIndex)
            if (result >= 0) result else (-result - 2).coerceAtLeast(0)
        } }
        val index = (preview ?: current).coerceIn(starts.indices)
        val select by rememberUpdatedState<(Int) -> Unit> { target ->
            state.visible = false
            jump(starts[target.coerceIn(starts.indices)])
        }
        val previous = stringResource(R.string.turn_previous)
        val next = stringResource(R.string.turn_next)
        val latest by rememberUpdatedState(current)
        // Keep the touch origin fixed as the dial expands above and below the finger.
        Box(Modifier.size(52.dp).semantics(mergeDescendants = true) {
            customActions = buildList {
                if (index > 0) add(CustomAccessibilityAction(previous) { select(index - 1); true })
                if (index < starts.lastIndex) add(CustomAccessibilityAction(next) { select(index + 1); true })
            }
        }.pointerInput(starts.size, state) {
            val step = 32.dp.toPx()
            awaitEachGesture {
                val down = awaitFirstDown()
                held = true
                try {
                    val press = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                    val start = latest
                    position = start.toFloat()
                    preview = start
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    val released = verticalDrag(press.id) { change ->
                        val delta = change.position.y - change.previousPosition.y
                        change.consume()
                        position = (position - delta / step).coerceIn(0f, starts.lastIndex.toFloat())
                        val target = position.roundToInt()
                        if (preview != target) {
                            preview = target
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }
                    if (released && preview != start) preview?.let { select(it) }
                } finally {
                    preview = null
                    held = false
                }
            }
        }, contentAlignment = Alignment.Center) {
            val expanded = preview != null
            Surface(Modifier.requiredSize(52.dp, if (expanded) 288.dp else 48.dp),
                shape = RoundedCornerShape(if (expanded) 18.dp else 24.dp),
                color = Dsh.colors.bgLayer2.copy(alpha = .98f), shadowElevation = 4.dp) {
                Box(contentAlignment = Alignment.Center) {
                    if (expanded) Box(Modifier.size(42.dp, 32.dp).background(
                        Dsh.colors.brandPrimary.copy(alpha = .12f), CircleShape))
                    val radius = if (expanded) 4 else 0
                    for (i in maxOf(0, index - radius)..minOf(starts.lastIndex, index + radius)) {
                        val distance = if (expanded) i - position else 0f
                        Text((i + 1).toString(), Modifier.graphicsLayer {
                            translationY = distance * 32.dp.toPx()
                            alpha = (1f - abs(distance) * .2f).coerceAtLeast(0f)
                            scaleX = 1f - abs(distance) * .09f
                            scaleY = scaleX
                        }.then(if (i == index) Modifier else Modifier.clearAndSetSemantics {}),
                            style = DshType.s14m, fontSize = if (i == index) 18.sp else 15.sp,
                            color = if (i == index) Dsh.colors.brandPrimary else Dsh.colors.labelSecondary,
                            maxLines = 1)
                    }
                }
            }
        }
    }
}
