package io.github.jackwener.dsh.core.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember

private val lead = spring<Float>(dampingRatio = .75f, stiffness = 560f)
private val trail = spring<Float>(dampingRatio = .62f, stiffness = 245f)

// Positions are in tab widths. Each edge is an offset from its resting side of the first tab.
internal class JellyEdges(val start: State<Float>, val end: State<Float>)

@Composable
internal fun jellyEdges(selected: Int, motion: Boolean): JellyEdges {
    val target = selected.toFloat()
    val last = remember { intArrayOf(selected) }
    val forward = remember(selected) { selected > last[0] }
    androidx.compose.runtime.SideEffect { last[0] = selected }
    val start = animateFloatAsState(target, if (!motion) snap() else if (forward) trail else lead, label = "capsule start")
    val end = animateFloatAsState(target, if (!motion) snap() else if (forward) lead else trail, label = "capsule end")
    return remember(start, end) { JellyEdges(start, end) }
}

// Bound stretch on long jumps and compression on rapid reversals. Mirror only at draw time.
internal data class JellySpan(val left: Float, val width: Float)

internal fun jellySpan(start: Float, end: Float, count: Int, rtl: Boolean): JellySpan {
    val width = (1f + end - start).coerceIn(.8f, minOf(1.6f, count.toFloat()))
    val left = ((start + end + 1f - width) * .5f).coerceIn(0f, count - width)
    return JellySpan(if (rtl) count - width - left else left, width)
}
