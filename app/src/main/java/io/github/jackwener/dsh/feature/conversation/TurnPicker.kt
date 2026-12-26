package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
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
    var action by remember(state) { mutableIntStateOf(0) }
    val scrolling = list.isScrollInProgress
    LaunchedEffect(state.visible, scrolling, preview, action) {
        if (!scrolling && preview == null) {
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
            action++
            jump(starts[target.coerceIn(starts.indices)])
        }
        Surface(shape = RoundedCornerShape(25.dp), color = Dsh.colors.bgLayer2.copy(alpha = .97f),
            shadowElevation = 5.dp) {
            Column(Modifier.widthIn(min = 48.dp).pointerInput(starts.size) {
                var offset = 0f
                var start = 0
                detectVerticalDragGestures(onDragStart = {
                    start = current
                    offset = 0f
                    preview = start
                }, onDragCancel = { preview = null }, onDragEnd = {
                    preview?.let { if (it != start) select(it) }
                    preview = null
                }) { change, dy ->
                    change.consume()
                    offset += dy
                    preview = (start + (offset / 24.dp.toPx()).roundToInt()).coerceIn(starts.indices)
                }
            }, horizontalAlignment = Alignment.CenterHorizontally) {
                IconBtn(R.drawable.dsw_chevron_down_outline, { select(index - 1) }, Modifier.rotate(180f),
                    size = 44.dp, enabled = index > 0, contentDescription = stringResource(R.string.turn_previous))
                Text((index + 1).toString(), style = DshType.s14m, color = Dsh.colors.brandPrimary)
                Text("/ " + starts.size, Modifier.padding(horizontal = 8.dp), style = DshType.xxxs11,
                    color = Dsh.colors.labelSecondary)
                IconBtn(R.drawable.dsw_chevron_down_outline, { select(index + 1) }, size = 44.dp,
                    enabled = index < starts.lastIndex, contentDescription = stringResource(R.string.turn_next))
            }
        }
    }
}
