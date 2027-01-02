package io.github.jackwener.dsh.feature.conversation

import android.graphics.Color as AndroidColor
import android.webkit.WebView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.LocalSkin
import io.github.jackwener.dsh.core.designsystem.cardShape
import io.github.jackwener.dsh.core.designsystem.cardFrame
import io.github.jackwener.dsh.core.designsystem.SkinCardContent
import io.github.jackwener.dsh.feature.sessiondetails.createStaticHtmlWebView

@Composable
internal fun CardSurface(accent: Color? = null, modifier: Modifier = Modifier, compact: Boolean = false, content: @Composable ColumnScope.() -> Unit) = SkinCardContent {
    val outline = LocalSkin.current.cardShape
    val background = if (LocalSkin.current.cardFill.isNotEmpty()) modifier.background(Dsh.colors.bgLayer1, outline)
        else if (accent == null) modifier.background(Dsh.colors.inputMajor, outline)
        else modifier.background(Brush.linearGradient(listOf(accent.copy(alpha = .105f), accent.copy(alpha = .025f))), outline)
    Column(background.cardFrame(outline, if (compact) 11 else 15, border = accent?.copy(alpha = .2f) ?: Dsh.colors.borderL2),
        verticalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 8.dp), content = content)
}

internal fun cardGridColumns(width: Float, fontScale: Float) =
    if (width >= 302f * fontScale.coerceAtLeast(1f) && fontScale <= 1.25f) 2 else 1

@Composable
internal fun DisplayCards(data: ReplyPart.Cards) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val narrow = cardGridColumns(maxWidth.value, LocalDensity.current.fontScale) == 1
        val tile = if (data.cards.size == 1) maxWidth else minOf(maxWidth * .87f, 320.dp)
        when {
            data.layout == "carousel" -> Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                data.cards.forEach { CardTile(it, Modifier.width(tile), false) }
            }
            data.layout == "grid" && !narrow -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                data.cards.chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { CardTile(it, Modifier.weight(1f).fillMaxHeight(), true) }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                data.cards.forEach { CardTile(it, Modifier.fillMaxWidth(), data.layout == "compact") }
            }
        }
    }
}

@Composable
private fun CardTile(d: DisplayCard, modifier: Modifier, compact: Boolean) {
    val c = Dsh.colors
    val accent = when (d.color) {
        "green" -> c.success
        "orange" -> c.warnLabel
        "red" -> c.error
        "purple" -> if (c.isDark) Color(0xFFC0ABFF) else Color(0xFF6844BE)
        else -> c.labelSecondary
    }
    CardSurface(modifier = modifier, compact = compact) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (d.kind == "status") Box(Modifier.size(8.dp).background(accent, RoundedCornerShape(50)))
            d.icon?.let { Text(it, style = DshType.s14) }
            Text(d.title, Modifier.weight(1f), style = DshType.s14, color = c.labelPrimary, fontWeight = FontWeight.SemiBold)
            if (d.preview) Text("示例", color = c.labelSecondary, style = DshType.xxs12)
        }
        d.badge?.let { Text(it, Modifier.background(accent.copy(alpha = .1f), RoundedCornerShape(8.dp)).padding(6.dp, 2.dp), style = DshType.xxs12, color = c.labelPrimary) }
        val number = d.value ?: d.progress?.let { "${it.toString().removeSuffix(".0")}%" }
        if (number != null) Text(number + (if (d.value != null && d.unit != null) " ${d.unit}" else ""),
            fontSize = if (compact) 21.sp else 27.sp, lineHeight = if (compact) 26.sp else 33.sp, fontWeight = FontWeight.Bold, color = c.labelPrimary)
        d.progress?.let { pct ->
            val fraction by androidx.compose.animation.core.animateFloatAsState(pct / 100f, label = "progress")
            Box(Modifier.fillMaxWidth().height(6.dp).background(accent.copy(alpha = .15f), RoundedCornerShape(50))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(accent, RoundedCornerShape(50)))
            }
        }
        if (d.history.size > 1) Canvas(Modifier.fillMaxWidth().height(40.dp)) {
            val low = d.history.min(); val high = d.history.max()
            fun point(i: Int) = Offset(size.width * i / d.history.lastIndex,
                size.height * (if (high == low) .5f else .92f - .84f * ((d.history[i] - low) / (high - low))))
            for (i in 1..d.history.lastIndex) drawLine(accent, point(i-1), point(i), 2.dp.toPx(), StrokeCap.Round)
        }
        d.subtitle?.let { Text(it, style = DshType.xs13, color = c.labelSecondary) }
        d.description?.let { Text(it, style = DshType.s14, color = c.labelPrimary) }
        d.items.forEachIndexed { i, (key, value) ->
            if (d.kind == "list") Text("${i+1}.  $key · $value", style = DshType.xs13, color = c.labelPrimary)
            else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(key, Modifier.weight(1f), style = DshType.xs13, color = c.labelSecondary)
                Text(value, Modifier.weight(1.3f), style = DshType.xs13, color = c.labelPrimary)
            }
        }
    }
}

// Static fragments share the file preview sandbox, never its toolbar or scrolling surface.
@Composable
internal fun InlineStylePreview(data: ReplyPart.Html) {
    val ink = Dsh.colors.labelPrimary.toArgb() and 0xffffff
    val dark = Dsh.colors.isDark
    val density = LocalDensity.current
    val doc = remember(data, ink, dark, density.fontScale) {
        val scheme = if (dark) "dark" else "light"
        """<style>:root{color-scheme:$scheme}body{margin:0;color:#${ink.toString(16).padStart(6,'0')};font:${15f * density.fontScale}px/1.5 sans-serif;overflow-wrap:anywhere}*{box-sizing:border-box;max-width:100%;pointer-events:none!important;user-select:none!important}html,body{overflow:hidden!important}*{animation:none!important;transition:none!important}</style>${data.fragment}"""
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        key(doc, density.density, constraints.maxWidth) {
            InlineFragment(doc, data.fallback)
        }
    }
}

// Each WebView owns its callbacks. A late layout from an old width or off-screen
// instance must never publish a height into the current instance.
private class FragmentView {
    var active = true
    var listener: android.view.View.OnLayoutChangeListener? = null
}

internal fun fragmentHeight(height: Int): Dp? = if (height in 1..1024) height.coerceAtLeast(24).dp else null

@Composable
private fun InlineFragment(doc: String, fallback: String) {
    var height by remember { mutableStateOf(84.dp) }
    var visible by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    if (failed) { Text(fallback, style = DshType.s14); return }
    Box(Modifier.fillMaxWidth().height(height).onGloballyPositioned { visible = !it.boundsInWindow().isEmpty }
        .clearAndSetSemantics { contentDescription = fallback }) {
        if (visible) {
            val owner = remember { FragmentView() }
            AndroidView<android.view.View>(factory = { context ->
                try {
                    createStaticHtmlWebView(context, doc, onReady = ready@{ view ->
                        if (!owner.active) return@ready
                        fun resize() {
                            if (!owner.active || !view.isAttachedToWindow) return
                            val measured = fragmentHeight(view.contentHeight)
                            if (measured == null) failed = true else if (height != measured) height = measured
                        }
                        val listener = android.view.View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> resize() }
                        owner.listener = listener
                        view.addOnLayoutChangeListener(listener)
                        view.post { resize() }
                    }, onRenderFailure = { if (owner.active) failed = true }).apply {
                        setBackgroundColor(AndroidColor.TRANSPARENT)
                        isVerticalScrollBarEnabled = false; isHorizontalScrollBarEnabled = false
                        isFocusable = false; isClickable = false; isLongClickable = false
                        importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    }
                } catch (_: RuntimeException) { failed = true; android.view.View(context) }
            }, modifier = Modifier.matchParentSize().clip(RoundedCornerShape(12.dp)), onReset = null, onRelease = { view ->
                owner.active = false
                owner.listener?.let(view::removeOnLayoutChangeListener)
                owner.listener = null
                (view as? WebView)?.destroy()
            })
        }
    }
}
