package io.github.jackwener.dsh.core.designsystem

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import io.github.jackwener.dsh.R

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
    showLabels: Boolean = icon == null, role: Role = if (tabs) Role.Tab else Role.RadioButton,
    onSelect: (Int) -> Unit,
) {
    if (labels.isEmpty()) return
    val c = Dsh.colors
    val widths = weights ?: List(labels.size) { 1f }
    require(widths.size == labels.size && widths.all { it.isFinite() && it > 0 })
    val total = widths.sum()
    val valid = selected in labels.indices
    val index = selected.coerceIn(labels.indices)
    val spec = if (motion) tween<Float>(225, easing = SugarEase) else snap<Float>()
    val start = animateFloatAsState(widths.take(index).sum() / total, spec, label = "choice start")
    val fraction = animateFloatAsState(widths[index] / total, spec, label = "choice width")
    val track = when {
        c.controlTint != Color.Unspecified -> c.selectedFill
        c.isDark -> c.bgLayer3
        else -> Color(0xFFE5EBF5)
    }
    val face = c.selectionAccent
    val skin = LocalSkin.current
    val shape = skin.controlShape(Radius.lg)
    val outer = (skin.controlRadius ?: 16).dp
    val style = if (compact || labels.size > 3) DshType.xs13m else if (tabs) DshType.base16m else DshType.s14m
    Row(modifier.height(IntrinsicSize.Min).graphicsLayer { alpha = if (labels.indices.any(enabled)) 1f else .58f }.selectableGroup().drawWithCache {
        val inset = 3.dp.toPx()
        val bar = 3.dp.toPx()
        val radius = CornerRadius((outer.toPx() - inset).coerceAtLeast(0f))
        onDrawBehind {
            if (!tabs) drawRoundRect(track, cornerRadius = CornerRadius(outer.toPx()))
            if (!valid) return@onDrawBehind
            val cell = size.width * fraction.value
            val box = Size((cell - 2*inset).coerceAtLeast(0f), (size.height - 2*inset).coerceAtLeast(0f))
            val x = choiceLeft(start.value, fraction.value, layoutDirection) * size.width
            if (tabs) {
                val w = minOf(cell * .48f, 36.dp.toPx())
                drawRoundRect(c.selectionAccent, Offset(x+(cell-w)/2, size.height-bar), Size(w,bar), CornerRadius(bar/2))
            } else {
                val corner = Offset(x+inset, inset)
                drawRoundRect(face, corner, box, radius)
            }
        }
    }, verticalAlignment = Alignment.CenterVertically) {
        labels.forEachIndexed { index, label ->
            val selectedHere = selected == index
            val canSelect = enabled(index)
            val source = remember { MutableInteractionSource() }
            val color = when {
                selectedHere && !tabs -> c.onSelectionAccent
                !canSelect -> c.labelSecondary.copy(alpha = .65f)
                selectedHere -> c.selectionAccent
                else -> c.labelSecondary
            }
            Row(Modifier.weight(widths[index]).fillMaxHeight().heightIn(min = 48.dp)
                .then(if (!showLabels) Modifier.semantics { contentDescription = label } else Modifier)
                .pressMotion(source, shape).clip(shape)
                .selectable(selectedHere, source, null, enabled = canSelect,
                    role = role, onClick = { onSelect(index) })
                .padding(horizontal = if (compact) 3.dp else 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
                if (icon != null) icon(index, color)
                if (showLabels) Text(label, Modifier.weight(1f, fill = false), style = style,
                    fontWeight = if (selectedHere) FontWeight.SemiBold else FontWeight.Normal,
                    color = color, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                badge(index)?.let { count ->
                    Text(count, Modifier.background(if (selectedHere && tabs) c.selectionAccent else c.selectedFill, CircleShape)
                        .widthIn(min = 20.dp).padding(horizontal = 5.dp, vertical = 1.dp),
                        textAlign = TextAlign.Center, style = DshType.xxs12m,
                        color = if (selectedHere && tabs) c.onSelectionAccent else c.selectedInk)
                }
            }
        }
    }
}

internal fun choiceLeft(start: Float, width: Float, direction: LayoutDirection): Float =
    if (direction == LayoutDirection.Rtl) 1f - start - width else start
