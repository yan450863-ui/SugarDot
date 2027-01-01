package io.github.jackwener.dsh.feature.update

import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DDialogWindow
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.NightActionFill
import io.github.jackwener.dsh.core.designsystem.NightActionInk
import io.github.jackwener.dsh.core.designsystem.NightSugar

// Colours and motion are shared by the offer, history, download and installation states.
internal class UpdateColors(dark: Boolean) {
    val ink = if (dark) Color(0xFFD8DFE9) else Color(0xFF172238)
    val muted = if (dark) Color(0xFFACBAD3) else Color(0xFF61718B)
    val blue = if (dark) Color(0xFF3976F9) else Color(0xFF225CD9)
    val tint = if (dark) Color(0xFF253756) else Color(0xFFEAF1FF)
    val paper = if (dark) NightSugar.bgLayer1 else Color.White
    val rule = if (dark) Color(0xFF2B374E) else Color(0xFFE6ECF5)
    val warn = if (dark) NightSugar.error else Color(0xFFBC3448)
    val primaryFill = if (dark) NightActionFill else blue
    val dangerFill = if (dark) Color(0xFFA43E54) else warn
    val buttonInk = if (dark) NightActionInk else Color.White
    val sky = if (dark) Color(0xFF203D69) else Color(0xFFDCE9FF)
    val halo = if (dark) Color(0xFF332952) else Color(0xFFF1EFFF)
}

internal data class UpdateAction(val label: String, val run: () -> Unit)

@Composable
internal fun UpdatePanel(
    dismiss: () -> Unit,
    version: String,
    primary: UpdateAction,
    secondary: UpdateAction? = null,
    skip: (() -> Unit)? = null,
    installed: Boolean = false,
    danger: Boolean = false,
    quiet: Boolean = false,
    bytes: Long? = null,
    phase: Any = installed,
    content: @Composable (UpdateColors) -> Unit,
) {
    val dark = Dsh.colors.isDark
    val colors = remember(dark) { UpdateColors(dark) }
    val type = LocalTextStyle.current.copy(letterSpacing = 0.sp,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None))
    CompositionLocalProvider(LocalTextStyle provides type) {
        DDialogWindow(dismiss) {
            BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val compact = maxHeight <= 490.dp
                val narrow = maxWidth <= 370.dp
                val inset = if (narrow) 17.dp else 22.dp
                val entry = remember { Animatable(0f) }
                LaunchedEffect(Unit) { entry.animateTo(1f, tween(320, easing = CubicBezierEasing(.22f, .9f, .24f, 1.14f))) }
                val close by rememberUpdatedState(dismiss)
                // The platform dialog already dims the page underneath the floating card.
                Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { close() } })
                val shape = RoundedCornerShape(28.dp)
                Column(Modifier.padding(horizontal = if (narrow) 16.dp else 24.dp)
                    .widthIn(max = 392.dp).fillMaxWidth().heightIn(max = maxHeight - if (compact) 64.dp else 116.dp)
                    .graphicsLayer {
                        alpha = entry.value.coerceIn(0f, 1f)
                        scaleX = .96f + .04f * entry.value
                        scaleY = scaleX
                        translationY = 7.dp.toPx() * (1f - entry.value)
                    }
                    .dropShadow(shape, Shadow(65.dp, Color(0x24142D60), offset = DpOffset(0.dp, 22.dp)))
                    .dropShadow(shape, Shadow(9.dp, Color(0x142B4673), offset = DpOffset(0.dp, 3.dp)))
                    .clip(shape).background(colors.paper)
                    .pointerInput(Unit) { detectTapGestures { } }) {
                    UpdateHeader(colors, version, installed, bytes, narrow, compact)
                    val change = remember { Animatable(1f) }
                    var previous by remember { mutableStateOf(phase) }
                    LaunchedEffect(phase) {
                        if (previous != phase) {
                            previous = phase
                            change.snapTo(.2f)
                            change.animateTo(1f, tween(210, easing = LinearEasing))
                        }
                    }
                    Box(Modifier.weight(1f, fill = false).fillMaxWidth().padding(horizontal = inset)
                        .graphicsLayer { alpha = change.value; translationY = 5.dp.toPx() * (1f - change.value) }) {
                        content(colors)
                    }
                    Column(Modifier.fillMaxWidth().padding(horizontal = if (compact) 18.dp else inset)
                        .padding(top = if (compact) 10.dp else inset, bottom = when {
                            compact -> 10.dp
                            narrow -> 17.dp
                            skip != null -> 8.dp
                            else -> 18.dp
                        }), horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (secondary != null) PanelButton(secondary, colors.tint, colors.ink, Modifier.weight(1f))
                            PanelButton(primary, when {
                                quiet -> colors.tint
                                danger -> colors.dangerFill
                                else -> colors.primaryFill
                            }, if (quiet) colors.ink else colors.buttonInk, Modifier.weight(1.65f))
                        }
                        if (skip != null) PanelButton(UpdateAction(stringResource(R.string.upd_skip), skip),
                            Color.Transparent, colors.muted, Modifier.padding(top = if (compact) 0.dp else 7.dp), small = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateHeader(c: UpdateColors, version: String, installed: Boolean, bytes: Long?, narrow: Boolean, compact: Boolean) {
    val title = stringResource(if (installed) R.string.upd_latest_installed else R.string.upd_latest_title, version)
    val summary = stringResource(R.string.upd_release_notes)
    val size = bytes?.let { "${(it + 500_000) / 1_000_000} MB  ·  " }.orEmpty()
    Box(Modifier.fillMaxWidth().drawBehind {
        val w = this.size.width
        val h = this.size.height
        val dx = h * .0875f
        drawRect(Brush.linearGradient(0f to c.sky, .96f to c.paper,
            start = Offset((w - dx) / 2, 0f), end = Offset((w + dx) / 2, h)))
        val center = Offset(.9f * w, .08f * h)
        scale(1f, 1.02f * h / w, center) {
            drawCircle(Brush.radialGradient(listOf(c.halo, c.halo.copy(alpha = 0f)), center, .827f * w),
                radius = .827f * w, center = center)
        }
    }) {
        SugarArt(Modifier.align(Alignment.TopEnd).offset(x = 10.dp, y = when {
            compact -> (-5).dp
            narrow -> 14.dp
            else -> 3.dp
        }).then(if (compact) Modifier.width(100.dp) else Modifier.fillMaxWidth(if (narrow) .38f else .44f)))
        Column(Modifier.fillMaxWidth().padding(horizontal = if (narrow) 17.dp else 22.dp)
            .padding(top = if (compact) 10.dp else if (narrow) 22.dp else 30.dp,
                bottom = if (compact) 10.dp else if (narrow) 22.dp else 26.dp)) {
            Text(stringResource(R.string.upd_current_version, BuildConfig.VERSION_NAME),
                color = c.muted, fontWeight = FontWeight(550), fontSize = 13.sp, lineHeight = 23.25.sp)
            Text(if (compact) title else title.replace(" · SugarDot", " ·\nSugarDot"),
                Modifier.padding(top = 3.dp, bottom = 4.dp).semantics { heading() },
                color = c.ink, fontWeight = FontWeight(710), fontSize = if (compact) 20.sp else if (narrow) 22.sp else 26.sp,
                lineHeight = if (compact) 27.sp else if (narrow) 29.7.sp else 35.1.sp, letterSpacing = (-.5).sp)
            Text(size + summary, color = c.muted, fontSize = 13.sp, fontWeight = FontWeight.Medium, lineHeight = 23.25.sp)
        }
    }
}

@Composable
private fun SugarArt(modifier: Modifier) {
    val motion = rememberInfiniteTransition(label = "SugarDot")
    val ease = CubicBezierEasing(.42f, 0f, .58f, 1f)
    val float by motion.animateFloat(0f, 1f, infiniteRepeatable(tween(1900, easing = ease), RepeatMode.Reverse), label = "float")
    val shine by motion.animateFloat(1f, .38f, infiniteRepeatable(tween(2300, easing = ease), RepeatMode.Reverse), label = "shine")
    Box(modifier.aspectRatio(170f / 133f).drawBehind {
        val unit = size.width / 170f
        val center = Offset(86 * unit, 103 * unit)
        scale(1f, 9f / 53f, center) {
            drawCircle(Brush.radialGradient(listOf(Color(0x524386FA), Color(0x004386FA)), center, 53 * unit),
                radius = 53 * unit, center = center)
        }
    }) {
        Image(painterResource(R.drawable.update_gem), null, Modifier.fillMaxSize().graphicsLayer {
            transformOrigin = TransformOrigin(.5f, 64f / 133f)
            rotationZ = 10f - 5f * float
            translationY = -4f * size.width / 170f * float
        })
        Image(painterResource(R.drawable.update_stars), null, Modifier.fillMaxSize().graphicsLayer { alpha = shine })
    }
}

@Composable
private fun PanelButton(action: UpdateAction, fill: Color, ink: Color, modifier: Modifier, small: Boolean = false) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) .95f else 1f, tween(180, easing = CubicBezierEasing(.25f,.1f,.25f,1f)), label = "press")
    Box(modifier.heightIn(min = if (small) 42.dp else 48.dp)
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .clip(RoundedCornerShape(16.dp)).background(fill)
        .clickable(source, null, role = Role.Button, onClick = action.run)
        .padding(horizontal = if (small) 15.dp else 6.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        Text(action.label, color = ink, fontSize = if (small) 13.sp else 15.sp,
            fontWeight = if (small) FontWeight.Normal else FontWeight.SemiBold, lineHeight = 23.25.sp)
    }
}
