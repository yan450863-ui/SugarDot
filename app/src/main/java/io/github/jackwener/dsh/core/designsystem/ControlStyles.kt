package io.github.jackwener.dsh.core.designsystem

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.ThemeMode

// Keep touch, long press, scrolling and cancellation with the original input node.
internal val SugarEase = CubicBezierEasing(.22f, .72f, .18f, 1f)
internal val ActionBrush = Brush.horizontalGradient(listOf(Color(0xFF1765DA), Color(0xFF504CDB)))
private val DarkActionBrush = Brush.horizontalGradient(listOf(Color(0xFFABD6FF), Color(0xFFC9BFFF)))
internal val DshColors.actionBrush: Brush get() = if (isDark) DarkActionBrush else ActionBrush

@Composable
internal fun Modifier.pressMotion(source: MutableInteractionSource, shape: Shape, down: Float = .96f): Modifier {
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val scale = animateFloatAsState(if (pressed) down else 1f,
        if (pressed) tween(75, easing = SugarEase) else spring(dampingRatio = .8f, stiffness = 610f),
        visibilityThreshold = .0005f, label = "press")
    return graphicsLayer { scaleX = scale.value; scaleY = scale.value }
        .then(if (focused) Modifier.border(2.dp, Dsh.colors.selectionAccent, shape) else Modifier)
}

@Composable
internal fun Modifier.choiceTile(
    active: Boolean, shape: Shape = LocalSkin.current.controlShape(Radius.md), enabled: Boolean = true,
    role: Role = Role.RadioButton, idle: Color = Color.Transparent, selectedAlpha: Float = .73f, onClick: () -> Unit,
): Modifier {
    val c = Dsh.colors
    val source = remember { MutableInteractionSource() }
    val fill by animateColorAsState(if (active) c.selectedFill.copy(alpha = selectedAlpha) else idle,
        tween(150), label = "choice fill")
    val line by animateColorAsState(if (active) c.selectionAccent.copy(alpha = .48f) else Color.Transparent,
        tween(150), label = "choice edge")
    return pressMotion(source, shape, .984f).clip(shape).background(fill).border(1.dp, line, shape)
        .selectable(active, interactionSource = source, indication = null,
            enabled = enabled, role = role, onClick = onClick)
}

@Composable
internal fun ChoiceMark(selected: Boolean, modifier: Modifier = Modifier) {
    val c = Dsh.colors
    val progress = animateFloatAsState(if (selected) 1f else 0f, tween(170, easing = SugarEase), label = "choice mark")
    Box(modifier.size(20.dp).graphicsLayer {
        alpha = progress.value
        scaleX = .72f + .28f * progress.value
        scaleY = scaleX
    }.background(c.selectionAccent, CircleShape), contentAlignment = Alignment.Center) {
        DIcon(R.drawable.dsw_check_outline, size = 14.dp, tint = c.onSelectionAccent)
    }
}

/** Use a travelling underline for peer pages and an inset thumb for a single setting. */
@Composable
internal fun ChoiceStrip(
    labels: List<String>, selected: Int, modifier: Modifier = Modifier, tabs: Boolean = false,
    compact: Boolean = false, enabled: (Int) -> Boolean = { true },
    badge: (Int) -> String? = { null }, weights: List<Float>? = null,
    icon: (@Composable (Int, Color) -> Unit)? = null, motion: Boolean = true,
    artwork: ChoiceArtwork? = null,
    showLabels: Boolean = icon == null && artwork != ChoiceArtwork.DayNight, role: Role = if (tabs) Role.Tab else Role.RadioButton,
    onSelect: (Int) -> Unit,
) {
    if (labels.isEmpty()) return
    val c = Dsh.colors
    val widths = weights ?: List(labels.size) { 1f }
    require(widths.size == labels.size && widths.all { it.isFinite() && it > 0 })
    val total = widths.sum()
    val valid = selected in labels.indices
    val index = selected.coerceIn(labels.indices)
    val count = labels.size
    val base = if (compact || count > 3) DshType.xs13 else if (tabs) DshType.base16m else DshType.s14
    val connected = !tabs && weights == null && valid && count > 1
    val drag = remember { mutableStateOf<Float?>(null) }
    var pixels by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val pad = if (tabs) 0.dp else 3.dp
    val inner = with(density) { (pixels - 2 * pad.toPx()).coerceAtLeast(0f) }
    val slot = inner / count
    val pair = artwork == ChoiceArtwork.Reply
    val side = when { pair -> 4.dp; compact -> 3.dp; else -> 6.dp }
    val plain = showLabels && icon == null && labels.indices.none { badge(it) != null }
    val longest = if (plain && connected) {
        val measurer = rememberTextMeasurer()
        remember(measurer, labels, base) {
            labels.maxOf { measurer.measure(it, base, softWrap = false).size.width }
        }
    } else 0
    val needed = longest + with(density) { 2 * side.toPx() }
    val style = if (slot > 0 && longest > 0 && needed > slot && !pair)
        (if (base == DshType.xs13) DshType.xxs12 else DshType.xs13) else base
    // Keep each label at the centre of its original slot. At either end of travel
    // the closest moving edge can encroach by extra * (inner - slot).
    val extra = when {
        !connected -> 0f
        artwork == ChoiceArtwork.DayNight -> .30f
        !plain || slot <= needed -> 0f
        pair -> minOf(.30f, 1f - needed / slot)
        else -> minOf(.30f / (count - 1), (slot - needed - .06f * longest).coerceAtLeast(0f) / (2 * (inner - slot)))
    }
    val rest = (1f - extra) / count
    val position = drag.value ?: index.toFloat()
    val spec = if (!motion || drag.value != null) snap<Float>() else
        tween(if (tabs) 225 else 270, easing = if (tabs) SugarEase else StripEase)
    val shares = FloatArray(count)
    var pressure = 0f
    var start = 0f
    var fraction = 0f
    var before = 0f
    for (i in labels.indices) {
        val goal = (1f - abs(position - i)).coerceAtLeast(0f)
        val animated by animateFloatAsState(goal, spec, label = "choice share")
        val part = if (drag.value == null) animated else goal
        shares[i] = part
        pressure += part * (1f - part)
        val width = if (connected) rest else widths[i] / total
        start += before * part
        fraction += width * part
        before += width
    }
    val squeeze = (rest + extra - 1f / count) * (2f * pressure).coerceIn(0f, 1f)
    fraction += extra - squeeze
    start += squeeze / 2f
    val skin = LocalSkin.current
    val shape = skin.controlShape(Radius.lg)
    val outer = (skin.controlRadius ?: 15).dp
    val track = if (c.controlTint != Color.Unspecified) c.selectedFill else if (c.isDark) Color(0xFF111925) else Color(0xFFDFE6F0)
    val face = if (c.isDark) Color(0xFF344156) else Color.White
    val interact = labels.indices.any(enabled)
    var replay by remember { mutableIntStateOf(0) }
    val strip = if (compact && artwork == null && longest > 0) {
        val labelWidth = with(density) { longest.toDp() }
        modifier.widthIn(max = (labelWidth + 36.dp) * count + pad * 2)
    } else modifier
    Row(strip.height(IntrinsicSize.Min).graphicsLayer { alpha = if (interact) 1f else .58f }
        .selectableGroup().onSizeChanged { pixels = it.width }
        .then(if (connected && interact) Modifier.slideChoice(index, count, rest, drag, enabled, onSelect) else Modifier)
        .drawWithCache {
            val inset = pad.toPx()
            val bar = 3.dp.toPx()
            val top = if (artwork == null) 6.dp.toPx() else inset
            val area = size.width - 2 * inset
            val cell = area * fraction
            val x = inset + choiceLeft(start, fraction, layoutDirection) * area
            onDrawBehind {
                if (tabs) {
                    if (valid) {
                        val w = minOf(cell * .48f, 36.dp.toPx())
                        drawRoundRect(c.selectionAccent, Offset(x + (cell-w)/2, size.height-bar), Size(w,bar), CornerRadius(bar/2))
                    }
                } else {
                    val bounds = Size(size.width, size.height - 2 * top)
                    val radius = CornerRadius(outer.toPx())
                    drawRoundRect(track, Offset(0f, top), bounds, radius)
                    if (valid) {
                        val box = Size(cell, size.height-2*(top+inset))
                        val corner = CornerRadius((outer.toPx() - inset).coerceAtLeast(0f))
                        drawRoundRect(Color(0x10192D52), Offset(x, top+inset + 1.dp.toPx()), box, corner)
                        drawRoundRect(face, Offset(x, top+inset), box, corner)
                    }
                }
            }
        }.padding(horizontal = pad), verticalAlignment = Alignment.CenterVertically) {
        var prior = 0f
        labels.forEachIndexed { i, label ->
            val selectedHere = selected == i
            val canSelect = enabled(i)
            val source = remember { MutableInteractionSource() }
            val share = if (valid) shares[i] else 0f
            val color = if (canSelect) lerp(c.labelSecondary, c.selectionAccent, share)
                else c.labelSecondary.copy(alpha = .65f)
            val weight = if (connected) rest + extra * share else widths[i] / total
            val drift = if (pair || !showLabels) 0f else
                inner * extra * ((i + .5f) / count - prior - share / 2f)
            prior += share
            val align = if (!pair) Alignment.CenterHorizontally else if (i == 0) Alignment.Start else Alignment.End
            Row(Modifier.weight(weight).fillMaxHeight().heightIn(min = 48.dp)
                .then(if (!showLabels) Modifier.semantics { contentDescription = label } else Modifier)
                .pressMotion(source, shape).clip(shape)
                .selectable(selectedHere, source, null, enabled = canSelect, role = role, onClick = {
                    if (selectedHere && artwork != null) replay++
                    onSelect(i)
                })
                .padding(horizontal = side, vertical = if (tabs || artwork != null) 6.dp else 10.dp)
                .then(if (pair) Modifier.wrapContentWidth(align, unbounded = true) else Modifier),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp, align)) {
                val scale = if (tabs) 1f else .92f + (if (extra > 0f) .14f else .08f) * share
                if (artwork != null && (!pair || i == 1))
                    ChoiceGlyph(artwork, i, color, share, selectedHere, motion, replay)
                if (icon != null) icon(i, color)
                if (showLabels) Text(label, Modifier.then(if (pair) Modifier else Modifier.weight(1f, fill = false))
                    .offset { IntOffset(drift.roundToInt(), 0) }
                    .graphicsLayer { scaleX = scale; scaleY = scale }, style = style,
                    fontWeight = if (selectedHere && tabs) FontWeight.SemiBold else FontWeight.Normal,
                    color = color, textAlign = TextAlign.Center)
                if (pair && i == 0) ChoiceGlyph(ChoiceArtwork.Reply, i, color, share, selectedHere, motion, replay)
                badge(i)?.let { count ->
                    Text(count, Modifier.background(if (selectedHere && tabs) c.selectionAccent else c.selectedFill, CircleShape)
                        .widthIn(min = 20.dp).padding(horizontal = 5.dp, vertical = 1.dp),
                        textAlign = TextAlign.Center, style = DshType.xxs12m,
                        color = if (selectedHere && tabs) c.onSelectionAccent else c.selectedInk)
                }
            }
        }
    }
}

internal val CompactChoiceWidth = 110.dp

@Composable
internal fun DayNightChoice(motion: Boolean, enabled: Boolean = true, onChange: (ThemeMode, String) -> Unit) {
    val selected = if (Dsh.colors.isDark) 1 else 0
    val labels = listOf(stringResource(R.string.theme_light_mode), stringResource(R.string.theme_dark_mode))
    ChoiceStrip(labels, selected, Modifier.width(CompactChoiceWidth), compact = true, motion = motion,
        enabled = { enabled }, artwork = ChoiceArtwork.DayNight) { index ->
        if (index != selected) onChange(if (index == 0) ThemeMode.Light else ThemeMode.Dark, labels[index])
    }
}

private val StripEase = Easing { t ->
    t*t*(3f - 2f*t) + 1.6f*t*t*(1f-t)*(1f-t)
}

// Only a completed horizontal drag requests a change. Vertical scrolling and taps stay native.
@Composable
internal fun Modifier.slideChoice(
    selected: Int, count: Int, step: Float, drag: MutableState<Float?>,
    enabled: (Int) -> Boolean, onSelect: (Int) -> Unit,
): Modifier {
    val commit by rememberUpdatedState(onSelect)
    val allowed by rememberUpdatedState(enabled)
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    return pointerInput(selected, count, step, direction) {
        try {
            detectHorizontalDragGestures(
                onDragCancel = { drag.value = null },
                onDragEnd = {
                    val target = drag.value?.roundToInt()
                    drag.value = null
                    if (target != null && target != selected && allowed(target)) commit(target)
                }
            ) { change, dx ->
                change.consume()
                drag.value = ((drag.value ?: selected.toFloat()) + direction * dx / (size.width * step))
                    .coerceIn(0f, count - 1f)
            }
        } finally {
            drag.value = null
        }
    }
}

internal fun choiceLeft(start: Float, width: Float, direction: LayoutDirection): Float =
    if (direction == LayoutDirection.Rtl) 1f - start - width else start
