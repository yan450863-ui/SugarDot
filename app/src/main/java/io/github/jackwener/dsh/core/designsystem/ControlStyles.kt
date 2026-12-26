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
import androidx.compose.material3.ripple
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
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
    active: Boolean, shape: Shape = Radius.md, enabled: Boolean = true,
    role: Role = Role.RadioButton, idle: Color = Color.Transparent, selectedAlpha: Float = .73f, onClick: () -> Unit,
): Modifier {
    val c = Dsh.colors
    val source = remember { MutableInteractionSource() }
    val fill by animateColorAsState(if (active) c.selectedFill.copy(alpha = selectedAlpha) else idle,
        tween(150), label = "choice fill")
    val line by animateColorAsState(if (active) c.selectionAccent.copy(alpha = .48f) else Color.Transparent,
        tween(150), label = "choice edge")
    return pressMotion(source, shape, .984f).clip(shape).background(fill).border(1.dp, line, shape)
        .selectable(active, interactionSource = source, indication = ripple(color = c.selectionAccent),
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
    badge: (Int) -> String? = { null }, onSelect: (Int) -> Unit,
) {
    if (labels.isEmpty()) return
    val c = Dsh.colors
    val thumb = animateFloatAsState(selected.coerceIn(labels.indices).toFloat(),
        tween(225, easing = SugarEase), label = "selection position")
    val valid = selected in labels.indices
    val track = if (c.isDark) c.bgLayer3 else Color(0xFFE7EDF8)
    val face = if (c.isDark) c.selectedFill else Color.White
    val shape = Radius.lg
    val style = if (compact || labels.size > 3) DshType.xs13m else if (tabs) DshType.base16m else DshType.s14m
    Row(modifier.height(IntrinsicSize.Min).selectableGroup().drawWithCache {
        val cell = size.width / labels.size
        val inset = 3.dp.toPx()
        val bar = 3.dp.toPx()
        val radius = CornerRadius(13.dp.toPx())
        val box = Size((cell - 2*inset).coerceAtLeast(0f), (size.height - 2*inset).coerceAtLeast(0f))
        val edge = Stroke(1.dp.toPx())
        onDrawBehind {
            if (!tabs) drawRoundRect(track, cornerRadius = CornerRadius(16.dp.toPx()))
            if (!valid) return@onDrawBehind
            val x = (if (layoutDirection == LayoutDirection.Rtl) labels.lastIndex - thumb.value else thumb.value) * cell
            if (tabs) {
                val w = minOf(cell * .48f, 36.dp.toPx())
                drawRoundRect(c.selectionAccent, Offset(x+(cell-w)/2, size.height-bar), Size(w,bar), CornerRadius(bar/2))
            } else {
                val corner = Offset(x+inset, inset)
                drawRoundRect(Color(0x13183370), corner + Offset(0f, 1.dp.toPx()), box, radius)
                drawRoundRect(face, corner, box, radius)
                drawRoundRect(c.selectionAccent.copy(alpha = .16f), corner, box, radius, style = edge)
            }
        }
    }, verticalAlignment = Alignment.CenterVertically) {
        labels.forEachIndexed { index, label ->
            val selectedHere = selected == index
            val canSelect = enabled(index)
            val source = remember { MutableInteractionSource() }
            val color = when {
                !canSelect -> c.labelSecondary.copy(alpha = .6f)
                selectedHere -> c.selectionAccent
                else -> c.labelSecondary
            }
            Row(Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
                .pressMotion(source, shape).clip(shape)
                .selectable(selectedHere, source, ripple(color = c.selectionAccent), enabled = canSelect,
                    role = if (tabs) Role.Tab else Role.RadioButton, onClick = { onSelect(index) })
                .padding(horizontal = if (compact) 3.dp else 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
                Text(label, Modifier.weight(1f, fill = false), style = style,
                    fontWeight = if (selectedHere) FontWeight.SemiBold else FontWeight.Normal,
                    color = color, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                badge(index)?.let { count ->
                    Text(count, Modifier.background(if (selectedHere) c.selectionAccent else c.selectedFill, CircleShape)
                        .widthIn(min = 20.dp).padding(horizontal = 5.dp, vertical = 1.dp),
                        textAlign = TextAlign.Center, style = DshType.xxs12m,
                        color = if (selectedHere) c.onSelectionAccent else c.selectedInk)
                }
            }
        }
    }
}
