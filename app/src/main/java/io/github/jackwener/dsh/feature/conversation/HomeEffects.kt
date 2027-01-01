package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.designsystem.*

import android.graphics.BitmapFactory
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min

// A manual frame loop needs the same motion preferences as Compose animations.
@Composable
internal fun rememberHomeMotion(): Boolean {
    val context = LocalContext.current
    val manager = context.getSystemService(AccessibilityManager::class.java)
    var exploring by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { exploring = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    val scale = rememberCoroutineScope().coroutineContext[androidx.compose.ui.MotionDurationScale]
    return !exploring && (scale?.scaleFactor ?: 1f) > 0f && android.animation.ValueAnimator.areAnimatorsEnabled()
}

@Composable
internal fun HomeBackdrop(welcome: Boolean) {
    val skin = LocalSkin.current
    if (skin.wall != "glow" || skin.gradientEnd.isNotEmpty() || skin.base != "#e9e3fb" || skin.opacity != 62) {
        SkinBackdrop(skin, Dsh.colors.isDark, LocalSkinTrial.current.value?.image)
        return
    }
    val dark = Dsh.colors.isDark
    val base = if (dark) Dsh.colors.bgBase else ChatPalette.background
    val resources = LocalContext.current.resources
    val wallpaper by produceState<ImageBitmap?>(null, resources, dark) {
        value = if (dark) null else withContext(Dispatchers.Default) {
            BitmapFactory.decodeResource(resources, R.drawable.sugar_chat_background)?.asImageBitmap()
        }
    }
    Box(Modifier.fillMaxSize().background(base).drawWithCache {
        val r = size.minDimension.coerceAtLeast(1f) * .88f
        val left = Brush.radialGradient(listOf(Color(0x429ADFFF), Color(0x009ADFFF)),
            Offset(size.width * .04f, size.height * .34f), r)
        val right = Brush.radialGradient(listOf(Color(0x32B6A8F8), Color(0x00B6A8F8)),
            Offset(size.width * .96f, size.height * .19f), r)
        onDrawWithContent {
            drawContent()
            if (welcome) {
                val strength = if (dark) .28f else 1f
                drawRect(left, alpha = strength)
                drawRect(right, alpha = strength)
            }
        }
    }) {
        wallpaper?.let {
            Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop, alpha = if (welcome) .92f else .21f)
        }
    }
}

internal data class CrystalPose(val dy: Float, val tilt: Float, val sx: Float, val sy: Float)

internal fun crystalPose(time: Float, age: Float, width: Float): CrystalPose {
    val hover = (1f - cos((time % 4800f) * (2 * PI / 4800).toFloat())) * .5f
    fun pulse(start: Float, peak: Float, end: Float): Float {
        if (age <= start || age >= end) return 0f
        val p = if (age < peak) (age - start) / (peak - start) else (end - age) / (end - peak)
        return p * p * (3f - 2f * p)
    }
    val press = pulse(0f, 197f, 435f)
    val lift = pulse(197f, 435f, 820f)
    val amplitude = (width / 86f).coerceIn(0f, 1f)
    return CrystalPose(
        (-8f * hover + 6f * press - 14f * lift) * amplitude,
        2f * hover - 7f * press + 6f * lift,
        1f + .1f * press - .04f * lift, 1f - .08f * press + .05f * lift,
    )
}

// Reuse the star field's dp coordinates. Reduce decoration when the keyboard takes space.
internal fun DrawScope.crystalOrbits(center: Offset, width: Float, fieldWidth: Float, fieldHeight: Float, time: Float) {
    val r = min(width * 1.22f, min(fieldWidth * .38f, min(center.y - 5f, (fieldHeight - center.y) * .42f)))
    if (r < width * .76f || width < 36f || fieldHeight < 310f) return
    val blue = Color(0xFF619FF4)
    val violet = Color(0xFF9983EF)
    val angle = time % 22000f * 360f / 22000f
    drawCircle(blue, r * .86f, center, alpha = .24f, style = Stroke(.78f))
    rotate(28f + angle, center) {
        drawOval(violet, center - Offset(r, r * .94f), Size(2f * r, 1.88f * r), alpha = .22f, style = Stroke(.72f))
        val star = center + Offset(r, 0f)
        drawCircle(violet, 6f, star, alpha = .12f)
        drawCircle(violet, 2.4f, star, alpha = .82f)
    }
    rotate(-132f - angle * 2f, center) {
        val star = center + Offset(r * .86f, 0f)
        drawCircle(blue, 8f, star, alpha = .09f)
        drawCircle(blue, 4.6f, star, alpha = .24f)
        drawCircle(Color.White, 2.55f, star)
    }
    rotate(-9f, center) {
        val pos = center + Offset(-r * .88f, r * .29f)
        drawOval(blue, pos, Size(r * 1.76f, r * .6f), alpha = .27f, style = Stroke(.8f))
        drawOval(Color.White, pos + Offset(r * .12f, r * .08f), Size(r * 1.52f, r * .44f), alpha = .86f, style = Stroke(.8f))
    }
}

@Composable
internal fun Modifier.editorFlash(expanded: Boolean, enabled: Boolean): Modifier {
    val pulse = remember { Animatable(0f) }
    val tint = Dsh.colors.info
    LaunchedEffect(expanded, enabled) {
        pulse.snapTo(0f)
        if (expanded && enabled) {
            pulse.animateTo(1f, tween(170))
            pulse.animateTo(0f, tween(570))
        }
    }
    return drawWithContent {
        drawContent()
        val intensity = pulse.value
        if (intensity <= 0f) return@drawWithContent
        val radius = min(30.dp.toPx(), size.minDimension / 2f)
        for (i in 1..3) {
            val inset = (i - 1) * 1.dp.toPx()
            if (inset >= radius) break
            drawRoundRect(tint, Offset(inset, inset), Size(size.width - 2 * inset, size.height - 2 * inset),
                CornerRadius(radius - inset), alpha = intensity * .56f / (i * i), style = Stroke(1.55.dp.toPx()))
        }
    }
}

internal suspend fun Animatable<Float, androidx.compose.animation.core.AnimationVector1D>.buttonPulse(start: Float) {
    snapTo(start)
    animateTo(1.055f, tween(140))
    animateTo(1f, tween(120))
}
