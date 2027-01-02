package io.github.jackwener.dsh.core.designsystem

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.jackwener.dsh.R
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.basic.MochiCheckboxDefaults
import ui.feice.mochi.basic.MochiRadioButton
import ui.feice.mochi.basic.MochiRadioButtonDefaults
import ui.feice.mochi.basic.MochiSlider
import ui.feice.mochi.basic.MochiSliderDefaults

// A small component kit mirroring dsh ui-primitives (Button, Switch, StateDot, DisclosureRow,
// TextShimmer, Pill, SegmentedControl, Menu, Modal, RiskConfirmation, settings cards).

fun Modifier.hairline(shape: Shape, color: Color) = border(Hairline, color, shape)

/** dsh elevation: a 0.5 px stroke as the first layer plus a very soft shadow. */
@Composable
fun Modifier.elevated(shape: Shape, stroke: Color = Dsh.colors.borderL2, elevation: Dp = 6.dp) =
    shadow(elevation, shape, ambientColor = Color(0x100F2A5A), spotColor = Color(0x100F2A5A)).border(Hairline, stroke, shape)

@Composable
fun DIcon(@DrawableRes res: Int, modifier: Modifier = Modifier, size: Dp = 16.dp, tint: Color = LocalContentColor.current, contentDescription: String? = null) =
    Icon(painterResource(res), contentDescription, modifier.size(size), tint = tint)

@Composable
fun Modifier.pressable(onClick: () -> Unit, shape: Shape = Radius.md, enabled: Boolean = true,
                       onLongClick: (() -> Unit)? = null, onClickLabel: String? = null): Modifier {
    val src = remember { MutableInteractionSource() }
    return pressMotion(src, shape).clip(shape).combinedClickable(src, null, enabled = enabled,
        role = Role.Button, onClickLabel = onClickLabel, onLongClick = onLongClick, onClick = onClick)
}

/** Compact icon button (dsh R8 icon button): a 40 dp box; Compose extends the touch target to 48 dp. */
@Composable
fun IconBtn(
    @DrawableRes res: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    size: Dp = 40.dp,
    iconSize: Dp = 16.dp,
    tint: Color = Dsh.colors.labelSecondary,
    enabled: Boolean = true,
    shape: Shape = Radius.sm,
) {
    val source = remember { MutableInteractionSource() }
    IconButton(onClick, modifier.size(size).pressMotion(source, shape).clip(shape), enabled = enabled, interactionSource = source) {
        DIcon(res, size = iconSize, tint = if (enabled) tint else tint.copy(alpha = tint.alpha * .38f),
            contentDescription = contentDescription)
    }
}

enum class BtnVariant { Primary, Outline, Ghost, Danger, Info }
enum class BtnSize(val height: Dp, val hPad: Dp, val style: TextStyle, val shape: Shape) {
    Sm(34.dp, 12.dp, DshType.xxs12m, Radius.md), Md(42.dp, 16.dp, DshType.s14, Radius.lg), Lg(50.dp, 20.dp, DshType.s14m, Radius.xl)
}

@Composable
fun DButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: BtnVariant = BtnVariant.Primary,
    size: BtnSize = BtnSize.Md,
    enabled: Boolean = true,
    @DrawableRes icon: Int? = null,
    iconTint: Color? = null,
) {
    val c = Dsh.colors
    val sugar = LocalSugarSettings.current
    val minHeight = if (sugar) maxOf(44.dp, size.height) else size.height
    val source = remember { MutableInteractionSource() }
    val buttonShape = LocalSkin.current.controlShape(if (sugar) Radius.lg else size.shape)
    val buttonModifier = modifier.heightIn(min = maxOf(minHeight, if (sugar) 48.dp else minHeight))
        .pressMotion(source, buttonShape).clip(buttonShape)
    val padding = PaddingValues(horizontal = size.hPad, vertical = 6.dp)
    val enabledAlpha = if (enabled) 1f else .52f
    val contentColor = when (variant) {
        BtnVariant.Primary -> if (enabled) c.labelOnPrimary else c.labelSecondary
        BtnVariant.Info -> if (enabled) c.onSelectionAccent else c.labelSecondary
        BtnVariant.Danger -> c.error
        BtnVariant.Outline -> c.labelPrimary
        BtnVariant.Ghost -> c.labelSecondary
    }
    val edge = when (variant) {
        BtnVariant.Primary, BtnVariant.Info -> Color.Transparent
        BtnVariant.Danger -> if (enabled) c.error.copy(alpha = .18f) else c.borderL2
        BtnVariant.Outline -> c.borderL3
        BtnVariant.Ghost -> Color.Transparent
    }
    val fg = contentColor.copy(alpha = enabledAlpha)
    val buttonFill = when {
        variant == BtnVariant.Ghost -> Color.Transparent
        !enabled -> c.bgLayer3
        variant == BtnVariant.Danger -> c.hoverDanger
        variant == BtnVariant.Outline -> c.bgLayer1
        variant == BtnVariant.Info -> c.selectionAccent
        else -> c.brandPrimary
    }
    Row(buttonModifier.background(buttonFill, buttonShape).border(Hairline, edge, buttonShape)
        .clickable(source, null, enabled, role = Role.Button, onClick = onClick)
        .padding(padding), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        CompositionLocalProvider(LocalContentColor provides fg) {
            if (icon != null) {
                DIcon(icon, size = 16.dp, tint = (iconTint ?: fg).copy(alpha = (iconTint ?: fg).alpha * enabledAlpha))
                Spacer(Modifier.width(6.dp))
            }
            Text(text, style = size.style, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun DSwitch(checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    SwitchControl(checked, switchChange(checked, onChange), enabled)
}

@Composable
internal fun NamedSwitch(label: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    SwitchControl(checked, switchChange(checked, change, label), enabled,
        Modifier.semantics { contentDescription = label })
}

// A null handler delegates both touch and accessibility to the containing row.
@Composable
internal fun SwitchControl(checked: Boolean, change: ((Boolean) -> Unit)?, enabled: Boolean, modifier: Modifier = Modifier) {
    val c = Dsh.colors
    val drag = remember { mutableStateOf<Float?>(null) }
    val source = remember { MutableInteractionSource() }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val index = if (checked) 1 else 0
    val target = drag.value ?: index.toFloat()
    val progress by animateFloatAsState(target,
        if (drag.value != null) androidx.compose.animation.core.snap()
        else tween(175, easing = { t -> t*t*(3f - 2f*t) }), label = "switch")
    val tick by animateFloatAsState(index.toFloat(), tween(if (checked) 150 else 90,
        delayMillis = if (checked) 35 else 0, easing = SugarEase), label = "switch check")
    val input = if (change == null) Modifier else {
        fun request(next: Boolean) {
            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
            change(next)
        }
        Modifier.toggleable(checked, source, indication = null, enabled = enabled, role = Role.Switch,
            onValueChange = ::request)
            .then(if (enabled) Modifier.slideChoice(index, 2, 20f / 52f, drag, { true }) { request(it == 1) }
                else Modifier)
    }
    val focus by source.collectIsFocusedAsState()
    Canvas(modifier.size(52.dp, 48.dp).then(input).graphicsLayer { alpha = if (enabled) 1f else .48f }) {
        val p = drag.value ?: progress
        val off = if (c.isDark) Color(0xFF505D72) else Color(0xFFC9D2E0)
        val blue = if (c.isDark && c.controlTint == Color.Unspecified) Color(0xFF4072D3) else c.selectionAccent
        val top = Offset(0f, center.y - 16.dp.toPx())
        val bounds = androidx.compose.ui.geometry.Size(size.width, 32.dp.toPx())
        val radius = androidx.compose.ui.geometry.CornerRadius(16.dp.toPx())
        drawRoundRect(androidx.compose.ui.graphics.lerp(off, blue, p), top, bounds, radius)
        if (focus) drawRoundRect(c.selectionAccent, top, bounds, radius, style = Stroke(2.dp.toPx()))
        val x = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) 1f-p else p
        val mid = Offset(16.dp.toPx() + (size.width - 32.dp.toPx()) * x, center.y)
        drawCircle(Color(0x15152540), 12.dp.toPx(), mid + Offset(0f, 1.dp.toPx()))
        val thumb = if (c.controlTint == Color.Unspecified) c.switchThumbOff
            else androidx.compose.ui.graphics.lerp(c.switchThumbOff, c.controlThumb, p)
        drawCircle(thumb, 12.dp.toPx(), mid)
        if (tick > 0f) {
            val a = mid + Offset(-5.dp.toPx(), 0f)
            val b = mid + Offset(-1.5.dp.toPx(), 3.4.dp.toPx())
            val end = mid + Offset(5.dp.toPx(), -3.5.dp.toPx())
            val ink = if (c.controlTint == Color.Unspecified) Color(0xFF2461D6) else c.selectionAccent
            drawLine(ink, a, a + (b-a) * (tick * 3).coerceAtMost(1f), 2.2.dp.toPx(), StrokeCap.Round)
            if (tick > 1f/3f) drawLine(ink, b, b + (end-b) * ((tick*3-1)/2), 2.2.dp.toPx(), StrokeCap.Round)
        }
    }
}

@Composable
fun DCheckbox(checked: Boolean, onChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = Dsh.colors
    MochiCheckbox(checked, onChange, modifier, enabled, colors = MochiCheckboxDefaults.colors(
        checked = c.selectionAccent, ring = c.labelTertiary, checkmark = c.onSelectionAccent))
}

@Composable
internal fun DRadioButton(selected: Boolean, onClick: (() -> Unit)?, enabled: Boolean = true) {
    val c = Dsh.colors
    MochiRadioButton(selected, onClick, enabled = enabled,
        colors = MochiRadioButtonDefaults.colors(c.selectionAccent, c.labelTertiary))
}

@Composable
internal fun DSlider(value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f, enabled: Boolean = true, steps: Int = 0,
    accent: Color = Dsh.colors.selectionAccent, onValueChangeFinished: (() -> Unit)? = null) {
    val c = Dsh.colors
    MochiSlider(value, onValueChange, modifier, enabled = enabled, valueRange = valueRange, steps = steps,
        onValueChangeFinished = onValueChangeFinished,
        colors = MochiSliderDefaults.colors(activeTrack = accent, inactiveTrack = c.borderL3,
            thumb = if (accent == c.selectionAccent) c.controlThumb else Color.White))
}

enum class DotKind { Done, Warn, Error, Idle, Info }

/** dsh StateDot: solid status dots plus the ongoing spinner. */
@Composable
fun StateDot(kind: DotKind, size: Dp = 6.dp) {
    val c = Dsh.colors
    Box(Modifier.size(size).clip(CircleShape).background(when (kind) {
        DotKind.Done -> c.success; DotKind.Warn -> c.warn; DotKind.Error -> c.error; DotKind.Idle -> c.idle; DotKind.Info -> c.business
    }))
}

/** Rotating arc, 1.5 s per turn (StateDot ongoing). */
@Composable
fun Spinner(size: Dp = 14.dp, color: Color = Dsh.colors.labelTertiary, stroke: Dp = 1.5.dp) {
    val angle = rememberInfiniteTransition(label = "spin")
        .animateFloat(0f, 360f, infiniteRepeatable(tween(1500, easing = LinearEasing)), label = "a").value
    Canvas(Modifier.size(size).rotate(angle)) {
        val w = stroke.toPx()
        drawCircle(color.copy(alpha = 0.25f), style = Stroke(w), radius = this.size.minDimension / 2 - w)
        drawArc(color, -90f, 100f, false, style = Stroke(w, cap = StrokeCap.Round),
            topLeft = Offset(w, w), size = androidx.compose.ui.geometry.Size(this.size.width - 2 * w, this.size.height - 2 * w))
    }
}

/**
 * dsh TextShimmer: a highlight band sweeps across "in progress" text during the first two thirds
 * of a 1.5 s loop. Implemented as an animated gradient brush on the text itself.
 */
@Composable
fun ShimmerText(
    text: String,
    style: TextStyle,
    color: Color,
    active: Boolean,
    modifier: Modifier = Modifier,
    highlight: Color = Dsh.colors.labelShimmer,
    maxLines: Int = 1,
) {
    if (!active) {
        Text(text, modifier, style = style, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
        return
    }
    val progress = rememberInfiniteTransition(label = "shimmer").animateFloat(
        -1f, 2f, infiniteRepeatable(tween(1500, easing = LinearEasing), RepeatMode.Restart, StartOffset(300)), label = "s")
    val highlightColor = if (highlight.alpha < 1f) lerpOver(color, highlight) else highlight
    Text(text, modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithCache {
        val width = size.width.coerceAtMost(1200f).coerceAtLeast(200f)
        onDrawWithContent {
            drawContent()
            val offset = width * progress.value
            drawRect(Brush.linearGradient(
                0f to color, 0.4f to highlightColor, 0.6f to highlightColor, 1f to color,
                start = Offset(offset - width * 0.5f, 0f), end = Offset(offset + width * 0.5f, width * 0.27f),
            ), blendMode = BlendMode.SrcIn)
        }
    }, style = style, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

private fun lerpOver(base: Color, over: Color): Color {
    val a = over.alpha
    return Color(base.red * (1 - a) + over.red * a, base.green * (1 - a) + over.green * a, base.blue * (1 - a) + over.blue * a, 1f)
}

/**
 * dsh DisclosureRow: a compact 24 dp row [16 box · 14 icon] · title · dot · summary, tertiary
 * text; the icon cross-fades to a chevron while open.
 */
@Composable
fun DisclosureRow(
    @DrawableRes icon: Int,
    title: String,
    summary: String?,
    expanded: Boolean,
    onToggle: (() -> Unit)?,
    modifier: Modifier = Modifier,
    live: Boolean = false,
    summaryColor: Color = Dsh.colors.labelTertiary,
    titleColor: Color = Dsh.colors.labelTertiary,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = Dsh.colors
    Row(
        modifier.fillMaxWidth().heightIn(min = 32.dp)
            .then(if (onToggle != null) Modifier.pressable(onToggle, Radius.sm) else Modifier)
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
            Crossfade(expanded, animationSpec = tween(100), label = "icon") { open ->
                if (open) DIcon(R.drawable.dsw_chevron_down_outline, size = 14.dp, tint = c.labelTertiary)
                else DIcon(icon, size = 14.dp, tint = c.labelTertiary)
            }
        }
        Spacer(Modifier.width(6.dp))
        ShimmerText(title, DshType.row13, titleColor, live && summary.isNullOrEmpty(), Modifier.widthIn(max = 220.dp))
        if (!summary.isNullOrEmpty()) {
            Box(Modifier.padding(horizontal = 6.dp).size(2.dp).clip(CircleShape).background(c.labelCaption))
            ShimmerText(summary, DshType.row13, summaryColor, live, Modifier.weight(1f))
        } else Spacer(Modifier.weight(1f))
        trailing?.invoke(this)
    }
}

@Composable
fun ExpandBody(visible: Boolean, animate: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    if (!animate) {
        if (visible) Column(content = content)
        return
    }
    AnimatedVisibility(visible, enter = fadeIn(tween(160)) + androidx.compose.animation.expandVertically(tween(160)),
        exit = fadeOut(tween(100)) + androidx.compose.animation.shrinkVertically(tween(160))) {
        Column(content = content)
    }
}

enum class Tone { Neutral, Info, Success, Warn, Error }

/** Read-only capsule (dsh Tag / Pill). */
@Composable
fun Tag(text: String, tone: Tone = Tone.Neutral, modifier: Modifier = Modifier, mono: Boolean = false) {
    val c = Dsh.colors
    val (bg, fg) = when (tone) {
        Tone.Neutral -> c.selector to c.labelSecondary
        Tone.Info -> c.businessTertiary to c.link
        Tone.Success -> c.successTertiary to c.success
        Tone.Warn -> c.warnTertiary to c.warnLabel
        Tone.Error -> c.hoverDanger to c.error
    }
    Text(text, modifier.clip(CircleShape).background(bg).padding(horizontal = 7.dp, vertical = 1.dp),
        style = if (mono) DshType.mono11.copy(lineHeight = DshType.xxs12.lineHeight) else DshType.xxxs11m.copy(lineHeight = DshType.xxs12.lineHeight), color = fg, maxLines = 1)
}

/** Selectable capsule for filters (dsh Pill). */
@Composable
fun FilterPill(text: String, selected: Boolean, onClick: () -> Unit) {
    val c = Dsh.colors
    val shape = CircleShape
    val source = remember { MutableInteractionSource() }
    val fill by androidx.compose.animation.animateColorAsState(
        if (selected) c.selectedFill else if (c.isDark) c.bgLayer2 else c.bgModule,
        animationSpec = tween(140), label = "filter state")
    Box(Modifier.heightIn(min = 48.dp).pressMotion(source, shape).clip(shape).background(fill)
        .border(Hairline, if (selected) c.selectionAccent.copy(alpha = .42f) else c.borderL2, shape)
        .toggleable(selected, source, null, role = Role.Checkbox, onValueChange = { onClick() })
        .padding(horizontal = 12.dp, vertical = 7.dp), contentAlignment = Alignment.Center) {
        Text(text, style = DshType.xs13m, color = if (selected) c.selectedInk else c.labelSecondary,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, compact: Boolean = false) {
    ChoiceStrip(options, selected, modifier.then(if (compact) Modifier else Modifier.fillMaxWidth()), compact = compact, onSelect = onSelect)
}

// ---- menus ------------------------------------------------------------------------------------

/** dsh Menu: R16 surface, 4 dp padding, near-opaque menu fill, hairline stroke. */
@Composable
fun DMenu(
    expanded: Boolean, onDismiss: () -> Unit, modifier: Modifier = Modifier, offset: DpOffset = DpOffset(0.dp, 4.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = Dsh.colors
    DropdownMenu(
        expanded, onDismiss, modifier.widthIn(min = 200.dp).padding(horizontal = 4.dp), offset = offset,
        shape = Radius.lg, containerColor = if (c.isDark) Color(0xFF303136) else Color(0xFFF8F9FA),
        tonalElevation = 0.dp, shadowElevation = 8.dp,
        border = androidx.compose.foundation.BorderStroke(Hairline, c.borderL2), content = content,
    )
}

@Composable
fun MenuItem(
    text: String,
    onClick: () -> Unit,
    @DrawableRes icon: Int? = null,
    description: String? = null,
    selected: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = Dsh.colors
    val fg = if (danger) c.error else c.labelPrimary
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (description == null) 48.dp else 56.dp)
            .clip(Radius.md).background(if (selected) c.selectedFill.copy(alpha = if (c.isDark) .7f else .72f) else Color.Transparent)
            .alpha(if (enabled) 1f else 0.46f).pressable(onClick, Radius.md, enabled)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (icon != null) DIcon(icon, size = 16.dp, tint = if (danger) c.error else c.menuIcon)
        Column(Modifier.weight(1f)) {
            Text(text, style = DshType.xs13, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (description != null) Text(description, style = DshType.xxs12, color = c.labelCaption, maxLines = 2)
        }
        trailing?.invoke()
        if (selected) DIcon(R.drawable.dsw_check_outline, size = 14.dp, tint = c.selectionAccent)
    }
}

@Composable
fun MenuSectionTitle(text: String) =
    Text(text, Modifier.padding(start = 8.dp, top = 8.dp, bottom = 2.dp), style = DshType.xxxs11m, color = Dsh.colors.labelTertiary)

@Composable
fun MenuDivider() = Box(Modifier.padding(vertical = 4.dp, horizontal = 8.dp).fillMaxWidth().height(Hairline).background(Dsh.colors.borderL2))

// ---- dialogs ----------------------------------------------------------------------------------

@Composable
internal fun DDialogWindow(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        FeedbackHost(newWindow = true, content = content)
    }
}

/** Shared frame for centered dialogs, including settings pickers. */
@Composable
internal fun DDialogFrame(onDismiss: () -> Unit, maxWidth: Dp = 420.dp, content: @Composable ColumnScope.() -> Unit) {
    val c = Dsh.colors
    DDialogWindow(onDismiss) {
        Column(Modifier.padding(24.dp).widthIn(max = maxWidth).fillMaxWidth()
            .elevated(Radius.panel, c.borderL4, 12.dp).clip(Radius.panel).background(c.bgLayer2),
            content = content)
    }
}

@Composable
fun DDialog(
    onDismiss: () -> Unit,
    title: String,
    buttons: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = Dsh.colors
    DDialogFrame(onDismiss) {
        Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(title, style = DshType.l20, color = c.labelPrimary)
            // Long content (e.g. the skills found in a repository, #76) scrolls between the fixed title and buttons.
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                CompositionLocalProvider(LocalContentColor provides c.labelSecondary) { content() }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), content = buttons)
        }
    }
}

/** dsh RiskConfirmation: the confirm button stays disabled until the risk checkbox is ticked. */
@Composable
fun RiskConfirmDialog(title: String, body: String, check: String, confirm: String, cancel: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    var ok by remember { mutableStateOf(false) }
    // Taps already in flight when the dialog pops up (e.g. a double tap on the menu) must not tick or confirm it.
    val shownAt = remember { android.os.SystemClock.uptimeMillis() }
    val settled = { android.os.SystemClock.uptimeMillis() - shownAt >= 500 }
    DDialog(onDismiss, title, buttons = {
        DButton(cancel, onDismiss, variant = BtnVariant.Outline)
        DButton(confirm, { if (ok && settled()) onConfirm() }, enabled = ok)
    }) {
        Text(body, style = DshType.s14, color = Dsh.colors.labelSecondary)
        Row(Modifier.toggleable(ok, role = Role.Checkbox) { if (settled()) ok = it }.heightIn(min = 40.dp).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DCheckbox(ok, null)
            Text(check, style = DshType.s14, color = Dsh.colors.labelPrimary)
        }
    }
}

// ---- inputs -----------------------------------------------------------------------------------

@Composable
fun DInput(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    singleLine: Boolean = true,
    secret: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    minHeight: Dp = 40.dp,
    enabled: Boolean = true,
    isError: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = Int.MAX_VALUE,
    trailing: (@Composable () -> Unit)? = null,
    expandedContent: (@Composable () -> Unit)? = null,
    inputStyle: TextStyle = DshType.s14,
) {
    val c = Dsh.colors
    val shape = LocalSkin.current.controlShape(Radius.md)
    if (expandedContent == null) {
        OutlinedTextField(value, onChange, modifier.fillMaxWidth().heightIn(min = minHeight),
            enabled = enabled, textStyle = inputStyle, singleLine = singleLine, minLines = minLines, maxLines = maxLines,
            isError = isError, shape = shape, keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            placeholder = { Text(placeholder, style = inputStyle, color = c.labelCaption) }, trailingIcon = trailing,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = c.labelPrimary, unfocusedTextColor = c.labelPrimary,
                focusedContainerColor = c.bgModule, unfocusedContainerColor = c.bgModule,
                disabledContainerColor = c.bgModule, errorContainerColor = c.bgModule,
                focusedBorderColor = c.info, unfocusedBorderColor = c.borderL2, errorBorderColor = c.error,
                cursorColor = c.business))
        return
    }
    var focused by remember { mutableStateOf(false) }
    val edge = when {
        isError -> c.error
        focused -> c.info
        else -> c.borderL2
    }
    BasicTextField(
        value, onChange, modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
        enabled = enabled,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        textStyle = inputStyle.copy(color = if (enabled) c.labelPrimary else c.labelSecondary),
        cursorBrush = SolidColor(c.business),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        decorationBox = { inner ->
            Column(Modifier.clip(shape).background(c.bgModule)
                .border(if (focused || isError) 1.dp else Hairline, edge, shape)) {
                Row(Modifier.heightIn(min = minHeight).padding(start = 12.dp, end = if (trailing == null) 12.dp else 2.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).padding(vertical = 9.dp)) {
                        if (value.isEmpty()) Text(placeholder, style = inputStyle, color = c.labelCaption)
                        inner()
                    }
                    trailing?.invoke()
                }
                HDivider(Modifier.padding(horizontal = 12.dp))
                expandedContent()
            }
        },
    )
}

// ---- settings cards -----------------------------------------------------------------------------

@Composable
fun SettingsCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    SkinCardContent {
        val c = Dsh.colors
        val shape = LocalSkin.current.cardShape
        Card(modifier.fillMaxWidth(), shape = shape, colors = CardDefaults.cardColors(
            containerColor = if (LocalSugarSettings.current || LocalSkin.current.cardFill.isNotEmpty()) c.bgLayer1 else c.bgLayer2,
            contentColor = c.labelPrimary)) {
            Column(Modifier.fillMaxWidth().cardFrame(shape), content = content)
        }
    }
}

@Composable
fun SettingsGroupTitle(text: String) {
    val sugar = LocalSugarSettings.current
    Text(text, Modifier.padding(start = 4.dp, top = if (sugar) 12.dp else 20.dp, bottom = if (sugar) 4.dp else 8.dp),
        style = DshType.xs13m, color = if (sugar) Dsh.colors.labelSecondary else Dsh.colors.labelTertiary)
}

@Composable
fun SettingsRowIcon(@DrawableRes icon: Int, tint: Color = Dsh.colors.labelSecondary) {
    SkinIcon(null, icon, 24.dp, tint)
}

/**
 * One settings row. On narrow screens dsh stacks the label above the control; short trailing
 * controls (switches, chevrons) stay inline.
 */
@Composable
fun SettingsRow(
    title: String,
    description: String? = null,
    onClick: (() -> Unit)? = null,
    divider: Boolean = true,
    stacked: Boolean = false,
    titleColor: Color = Dsh.colors.labelPrimary,
    leading: (@Composable () -> Unit)? = null,
    dividerInset: Dp = 16.dp,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = Dsh.colors
    val sugar = LocalSugarSettings.current
    val descriptionStyle = DshType.xs13
    val descriptionColor = if (sugar) c.labelSecondary else c.labelTertiary
    val titleStyle = if (sugar) DshType.base16 else DshType.s14
    val source = remember { MutableInteractionSource() }
    val rowShape = if (sugar) Radius.md else Radius.sm
    Column(Modifier.settingSearchTarget(title)) {
        if (divider) HDivider(Modifier.padding(start = if (sugar && leading != null) 54.dp else dividerInset))
        val base = if (sugar) Modifier.fillMaxWidth().heightIn(min = 58.dp)
            .then(if (onClick != null) Modifier.pressMotion(source, rowShape, .992f).clip(rowShape)
                .clickable(source, null, role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 18.dp, vertical = 8.dp)
            else Modifier.fillMaxWidth().then(if (onClick != null) Modifier.pressMotion(source, rowShape, .992f).clip(rowShape)
                .clickable(source, null, role = Role.Button, onClick = onClick) else Modifier).padding(horizontal = 16.dp, vertical = 12.dp)
        if (stacked) Column(base, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = titleStyle, color = titleColor)
                if (description != null) Text(description, style = descriptionStyle, color = descriptionColor)
            }
            CompositionLocalProvider(LocalSwitchTitle provides title) { trailing?.invoke() }
        } else Row(base, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            leading?.invoke()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = titleStyle, color = titleColor)
                if (description != null) Text(description, style = descriptionStyle, color = descriptionColor)
            }
            CompositionLocalProvider(LocalSwitchTitle provides title) { trailing?.invoke() }
        }
    }
}

@Composable
fun HDivider(modifier: Modifier = Modifier) = HorizontalDivider(modifier, thickness = Hairline, color = Dsh.colors.borderL2)

@Composable
fun Chevron(modifier: Modifier = Modifier, open: Boolean = false, size: Dp = 14.dp, tint: Color = Dsh.colors.labelTertiary) {
    val r by animateFloatAsState(if (open) 180f else 0f, tween(200), label = "chev")
    DIcon(R.drawable.dsw_chevron_down_outline, modifier.rotate(r), size = size, tint = tint)
}

/** Small top-bar for secondary screens (back · title · actions). */
@Composable
fun DTopBar(title: String, onBack: (() -> Unit)?, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    val settings = LocalSugarSettings.current
    Row(modifier.fillMaxWidth().heightIn(min = if (settings) 68.dp else 56.dp).padding(horizontal = if (settings) 12.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconBtn(R.drawable.dsw_chevron_left_outline, onBack, size = if (settings) 48.dp else 40.dp, iconSize = 18.dp, tint = Dsh.colors.labelPrimary,
            contentDescription = androidx.compose.ui.res.stringResource(R.string.back))
        else Spacer(Modifier.width(8.dp))
        Text(title, Modifier.weight(1f).padding(horizontal = 4.dp, vertical = if (settings) 4.dp else 0.dp),
            style = DshType.base16m, color = Dsh.colors.labelPrimary, maxLines = if (settings) 2 else 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

/** Empty-state text block. */
@Composable
fun EmptyNote(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(PaddingValues(24.dp)), style = DshType.s14, color = Dsh.colors.labelTertiary)

fun Modifier.circleBg(color: Color) = clip(RoundedCornerShape(50)).background(color)
