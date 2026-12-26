package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.*
import java.util.Locale
import kotlin.math.pow

internal val contextKinds = listOf("system", "tools", "chat", "results", "files", "memory", "skills")

internal fun contextPercent(value: Long, total: Long): String = when {
    total <= 0 -> "?"
    value <= 0 -> "0%"
    value * 1000 < total -> "<0.1%"
    else -> String.format(Locale.ROOT, "%.1f", value * 100.0 / total).removeSuffix(".0") + "%"
}

// Partition along the longer dimension. Keep a stable key when a tile moves between rows.
internal fun contextRects(weights: List<Long>, free: Float): Map<Int, Rect> {
    val output = mutableMapOf<Int, Rect>()
    val used = if (weights.none { it > 0 }) 0f else (1f - free.coerceIn(0f, 1f)).pow(.35f).coerceAtLeast(.22f)
    if (used < 1f) output[-1] = Rect(used, 0f, 1f, 1f)
    val floor = weights.sum().toDouble() * .054
    fun weight(i: Int) = maxOf(weights[i].toDouble(), floor)
    fun split(ids: List<Int>, r: Rect) {
        if (ids.isEmpty()) return
        if (ids.size == 1) { output[ids.first()] = r; return }
        val total = ids.sumOf(::weight)
        val cut = (1 until ids.size).minBy { kotlin.math.abs(ids.take(it).sumOf(::weight) / total - .5) }
        val part = (ids.take(cut).sumOf(::weight) / total).toFloat()
        if (r.width * 1.6f > r.height) {
            val x = r.left + part * r.width
            split(ids.take(cut), Rect(r.left, r.top, x, r.bottom))
            split(ids.drop(cut), Rect(x, r.top, r.right, r.bottom))
        } else {
            val y = r.top + part * r.height
            split(ids.take(cut), Rect(r.left, r.top, r.right, y))
            split(ids.drop(cut), Rect(r.left, y, r.right, r.bottom))
        }
    }
    split(weights.indices.filter { weights[it] > 0 }.sortedByDescending { weights[it] }, Rect(0f, 0f, used, 1f))
    return output
}

@Composable
internal fun ContextMap(parts: Map<String, Int>, measured: Long, window: Long, extra: Long) {
    val labels = stringArrayResource(R.array.work_parts).toList() + stringResource(R.string.w_used)
    val tones = listOf(Color(0xFF9265D9), Color(0xFF239C88), workBlue, Color(0xFFDE8837),
        Color(0xFF408EBE), Color(0xFFCE6D96), Color(0xFF91A344), workBlue)
    val raw = contextKinds.map { (parts[it] ?: 0).coerceAtLeast(0).toLong() }
    val sum = raw.sum()
    val baseline = measured.takeIf { it > 0 } ?: sum
    val used = baseline + extra
    if (used == 0L) return
    val counts = raw.mapIndexed { i, v -> (if (sum > 0) v * baseline / sum else 0L) + if (i == 2) extra else 0L }.toMutableList()
    counts.add(if (sum == 0L) baseline else 0L)
    val biggest = counts.indices.maxBy { counts[it] }
    counts[biggest] += used - counts.sum()
    val free = (window - used).coerceAtLeast(0)
    val rects = contextRects(counts, free.toFloat() / window.coerceAtLeast(1))
    val freeName = stringResource(R.string.w_free)
    val motion = rememberHomeMotion()
    var selected by remember { mutableStateOf<Int?>(null) }
    fun label(i: Int) = if (i < 0) freeName else labels[i]
    fun amount(i: Int) = if (i < 0) free else counts[i]
    fun color(i: Int) = if (i < 0) Color(0xFF8396AB) else tones[i]
    fun percent(i: Int) = contextPercent(amount(i), window.takeIf { it > 0 } ?: used)
    val focus = selected?.takeIf { it in rects } ?: biggest
    BoxWithConstraints(Modifier.fillMaxWidth().height(152.dp).clip(RoundedCornerShape(12.dp))) {
        val width = maxWidth
        val height = maxHeight
        rects.forEach { (i, dest) -> key(i) {
            val r by animateRectAsState(dest, if (motion) tween(270) else snap(), label = "context tile")
            val w = width * r.width
            val h = height * r.height
            val shape = RoundedCornerShape(7.dp)
            Box(Modifier.offset(width * r.left, height * r.top).size(w, h).padding(1.5.dp).clip(shape)
                .background(color(i).copy(alpha = if (i == selected) .36f else if (i < 0) .10f else .20f))
                .pressable({ selected = i }, shape, onClickLabel = label(i) + " " + percent(i)), contentAlignment = Alignment.Center) {
                if (w >= 42.dp && h >= 21.dp) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (h >= 40.dp) Text(label(i), color = workInk, style = DshType.xxxs11, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(percent(i), color = workInk, style = DshType.xxs12m, maxLines = 1)
                }
            }
        } }
    }
    val small = rects.filterValues { it.width < .22f || it.height < .28f }.keys.toList()
    small.chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            pair.forEach { i ->
                Row(Modifier.weight(1f).pressable({ selected = i }).padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.size(7.dp).background(color(i), RoundedCornerShape(2.dp)))
                    Text(label(i), Modifier.weight(1f), style = DshType.xxxs11, color = workInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(percent(i), style = DshType.xxxs11, color = workMuted)
                }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).background(color(focus), RoundedCornerShape(2.dp)))
        Text(label(focus), Modifier.weight(1f), color = workInk, style = DshType.xxs12m)
        val approx = if (focus in contextKinds.indices || extra > 0 || measured == 0L) "≈" else ""
        Text(approx + Fmt.tokens(amount(focus)) + " · " + percent(focus), color = workMuted, style = DshType.xxs12m)
    }
}
