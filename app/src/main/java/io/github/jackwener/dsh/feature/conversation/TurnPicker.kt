package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.input.pointer.PointerInputChange
import kotlinx.coroutines.delay
import kotlin.math.abs

internal fun turnStartIndices(rows: List<ConversationRow>, offset: Int): List<Int> = buildList {
    rows.forEachIndexed { index, row ->
        if (index == 0 || row.turn.key != rows[index - 1].turn.key) add(index + offset)
    }
}

private fun List<Int>.turnAt(item: Int): Int {
    val result = binarySearch(item)
    return if (result >= 0) result else (-result - 2).coerceAtLeast(0)
}

internal class TurnPickerState {
    private var originItem: Int? = null
    var visible by mutableStateOf(false)

    // Arm on a real drag only. Count the following fling, but not auto-follow or programmatic jumps.
    fun onMove(before: Int, after: Int, userInput: Boolean, boundaries: Lazy<List<Int>>) {
        if (originItem == null && userInput) originItem = before
        val origin = originItem ?: return
        if (after == before) return
        val starts = boundaries.value
        if (starts.size < 2) return
        val crossed = abs(starts.turnAt(after) - starts.turnAt(origin))
        if (crossed >= minOf(2, starts.lastIndex)) visible = true
    }

    fun endScroll() { originItem = null }
}

@Composable
internal fun TurnPicker(state: TurnPickerState, list: LazyListState, boundaries: Lazy<List<Int>>,
    modifier: Modifier, chronologicalIndex: (Int) -> Int = { it }, jump: (Int) -> Unit) {
    var preview by remember(state) { mutableStateOf<Int?>(null) }
    var held by remember(state) { mutableStateOf(false) }
    var opened by remember(state) { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val scrolling = list.isScrollInProgress
    LaunchedEffect(state.visible, scrolling, held) {
        if (!scrolling && !held) {
            state.endScroll()
            delay(2400)
            opened = false
            state.visible = false
        }
    }
    AnimatedVisibility(state.visible, modifier.padding(end = 10.dp), enter = fadeIn(tween(65)), exit = fadeOut()) {
        // Expanded tools, multiline answers and the optional lineage header do not count as turns.
        val starts = boundaries.value
        if (starts.size < 2) return@AnimatedVisibility
        val current by remember(list, starts, chronologicalIndex) { derivedStateOf {
            starts.turnAt(chronologicalIndex(list.firstVisibleItemIndex))
        } }
        val index = (preview ?: current).coerceIn(starts.indices)
        val select by rememberUpdatedState<(Int) -> Unit> { target ->
            opened = false
            state.visible = false
            jump(starts[target.coerceIn(starts.indices)])
        }
        val previous = stringResource(R.string.turn_previous)
        val next = stringResource(R.string.turn_next)
        val latest by rememberUpdatedState(current)
        // Keep the touch origin fixed as the dial expands above and below the finger.
        Box(Modifier.size(52.dp, 90.dp).semantics(mergeDescendants = true) {
            customActions = buildList {
                if (index > 0) add(CustomAccessibilityAction(previous) { select(index - 1); true })
                if (index < starts.lastIndex) add(CustomAccessibilityAction(next) { select(index + 1); true })
            }
        }.pointerInput(starts.size, state) {
            val step = 38.dp.toPx()
            awaitEachGesture {
                val down = awaitFirstDown()
                held = true
                try {
                    // A drag can start immediately. A stationary press opens the full dial early.
                    val first = withTimeoutOrNull(190L) {
                        var event: PointerInputChange
                        do {
                            event = awaitPointerEvent().changes.first { it.id == down.id }
                            if (event.isConsumed) return@withTimeoutOrNull event
                        } while (event.pressed && abs(event.position.y - down.position.y) < viewConfiguration.touchSlop)
                        event
                    }
                    if (first?.isConsumed == true) return@awaitEachGesture
                    val start = latest
                    if (first != null && !first.pressed) {
                        first.consume()
                        val offset = down.position.y - size.height / 2f
                        if (abs(offset) < 15.dp.toPx()) opened = !opened
                        else {
                            val target = start + if (offset < 0) -1 else 1
                            if (target in starts.indices) select(target)
                        }
                        return@awaitEachGesture
                    }
                    opened = false
                    preview = start
                    if (first == null) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    var target = start
                    var origin = down.position.y
                    var event = first
                    while (true) {
                        val change = event ?: awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        event = null
                        if (change.isConsumed) break
                        change.consume()
                        if (!change.pressed) {
                            if (target != start) select(target)
                            break
                        }
                        // Cross a detent at 65% of a step. Reversing requires passing back through
                        // a dead band so small tremors cannot toggle between adjacent turns.
                        val delta = (origin - change.position.y) / step
                        val ticks = (abs(delta) + .35f).toInt() * if (delta < 0) -1 else 1
                        val nextIndex = (target + ticks).coerceIn(starts.indices)
                        origin = if (nextIndex != target + ticks) change.position.y else origin - ticks * step
                        if (nextIndex != target) {
                            target = nextIndex
                            preview = target
                            haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        }
                    }
                } finally {
                    preview = null
                    held = false
                }
            }
        }, contentAlignment = Alignment.Center) {
            val expanded = preview != null || opened
            val center by animateFloatAsState(index.toFloat(), tween(if (expanded) 65 else 105), label = "turn dial")
            Surface(Modifier.requiredSize(52.dp, if (expanded) 288.dp else 90.dp),
                shape = RoundedCornerShape(if (expanded) 18.dp else 20.dp),
                color = Dsh.colors.bgLayer2.copy(alpha = .98f), shadowElevation = 4.dp) {
                Box(contentAlignment = Alignment.Center) {
                    if (expanded) Box(Modifier.size(42.dp, 32.dp).background(
                        Dsh.colors.brandPrimary.copy(alpha = .12f), CircleShape))
                    val radius = if (expanded) 4 else 1
                    for (i in maxOf(0, index - radius)..minOf(starts.lastIndex, index + radius)) {
                        val distance = i - center.coerceIn(index - 1f, index + 1f)
                        Text((i + 1).toString(), Modifier.graphicsLayer {
                            translationY = distance * (if (expanded) 32.dp else 28.dp).toPx()
                            alpha = (1f - abs(distance) * (if (expanded) .2f else .6f)).coerceAtLeast(0f)
                            scaleX = (1f - abs(distance) * .09f).coerceAtLeast(.5f)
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
