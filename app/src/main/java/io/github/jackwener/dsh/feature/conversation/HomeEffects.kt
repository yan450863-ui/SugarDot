package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.designsystem.*

import android.graphics.BitmapFactory
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.graphicsLayer
import io.github.jackwener.dsh.core.session.RowStatus
import java.util.Calendar
import kotlin.math.tanh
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.Skin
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

internal enum class HomePeriod(val fresh: Int, val resume: Int, val back: Int, val primary: Color, val secondary: Color, accent: Color) {
    Morning(R.array.starlight_morning, R.array.starlight_morning_resume, R.array.starlight_morning_back,
        Color(0xFFE99B4B), Color(0xFFE88B78), Color(0xFFB493CA)),
    Noon(R.array.starlight_noon, R.array.starlight_noon_resume, R.array.starlight_noon_back,
        Color(0xFF459BDC), Color(0xFF887BDA), Color(0xFF27ABB6)),
    Afternoon(R.array.starlight_afternoon, R.array.starlight_afternoon_resume, R.array.starlight_afternoon_back,
        Color(0xFF4799ED), Color(0xFF8F72E8), Color(0xFF27ABB6)),
    Evening(R.array.starlight_evening, R.array.starlight_evening_resume, R.array.starlight_evening_back,
        Color(0xFFC97489), Color(0xFF9371DA), Color(0xFFED9563)),
    Night(R.array.starlight_night, R.array.starlight_night_resume, R.array.starlight_night_back,
        Color(0xFF669DDC), Color(0xFF9483E3), Color(0xFF47B6CA));

    val stars = listOf(primary, secondary, accent)

    fun greetings(recent: Boolean, returning: Boolean, status: RowStatus) = when (status) {
        RowStatus.Running -> R.array.starlight_running
        RowStatus.Approval -> R.array.starlight_approval
        RowStatus.Question -> R.array.starlight_question
        RowStatus.Idle -> if (!recent) fresh else if (returning) back else resume
    }
}

internal fun homePeriod(hour: Int) = when (hour) {
    in 5..10 -> HomePeriod.Morning
    in 11..13 -> HomePeriod.Noon
    in 14..17 -> HomePeriod.Afternoon
    in 18..21 -> HomePeriod.Evening
    else -> HomePeriod.Night
}

@Composable
internal fun rememberHomePeriod(welcome: Boolean = true): HomePeriod {
    fun now() = homePeriod(Calendar.getInstance().get(Calendar.HOUR_OF_DAY))
    var period by remember { mutableStateOf(now()) }
    if (welcome) LifecycleResumeEffect(Unit) {
        period = now()
        onPauseOrDispose { }
    }
    return period
}

internal val Skin.defaultHomeBackground get() = wall == "glow" && gradientEnd.isEmpty() &&
    base == "#e9e3fb" && opacity == 62

@Composable
internal fun homeColors(period: HomePeriod): DshColors {
    val skin = LocalSkin.current
    return if (period == HomePeriod.Night && skin.defaultHomeBackground) remember(skin) {
        skin.palette(NightSugar).copy(bgLayer1 = Color(0xFF243961), labelPrimary = Color(0xFFF3F6FF))
    } else Dsh.colors
}

@Composable
internal fun NightHomeBars() {
    val view = LocalView.current
    val window = view.context.findActivity()?.window ?: return
    DisposableEffect(window) {
        val bars = WindowCompat.getInsetsController(window, view)
        val status = bars.isAppearanceLightStatusBars
        val navigation = bars.isAppearanceLightNavigationBars
        bars.isAppearanceLightStatusBars = false
        bars.isAppearanceLightNavigationBars = false
        onDispose {
            bars.isAppearanceLightStatusBars = status
            bars.isAppearanceLightNavigationBars = navigation
        }
    }
}

@Composable
internal fun HomeBackdrop(welcome: Boolean, period: HomePeriod = rememberHomePeriod(welcome), motion: Boolean = rememberHomeMotion()) {
    val skin = LocalSkin.current
    if (!skin.defaultHomeBackground) {
        SkinBackdrop(skin, Dsh.colors.isDark, LocalSkinTrial.current.value?.image)
        return
    }
    val dark = Dsh.colors.isDark
    val progress by animateFloatAsState(if (welcome) 1f else 0f, tween(if (motion) 340 else 0))
    val base = if (dark) Dsh.colors.bgBase else ChatPalette.background
    val resources = LocalContext.current.resources
    val wallpaper by produceState<ImageBitmap?>(null, resources, dark) {
        value = if (dark) null else withContext(Dispatchers.Default) {
            BitmapFactory.decodeResource(resources, R.drawable.sugar_chat_background)?.asImageBitmap()
        }
    }
    Box(Modifier.fillMaxSize().background(base).drawWithCache {
        if (period == HomePeriod.Night) {
            val sky = Brush.linearGradient(0f to Color(0xFF0F1937), .6f to Color(0xFF182A53),
                1f to Color(0xFF111B3D), end = Offset(size.width * .86f, size.height))
            val halo = Brush.radialGradient(listOf(Color(0xFF253F79), Color(0x00253F79)),
                Offset(size.width * .5f, size.height * .44f), size.minDimension * .7f)
            return@drawWithCache onDrawWithContent {
                val alpha = progress
                if (alpha < 1f) drawContent()
                if (alpha > 0f) {
                    drawRect(sky, alpha = alpha)
                    drawRect(halo, alpha = alpha)
                    val glow = Color(0xFF819BFF).copy(alpha = .095f * alpha)
                    drawOval(glow, Offset(size.width * .45f, -size.height * .36f), size * .61f)
                    drawOval(glow, Offset(size.width * .23f, size.height * .68f), size * 1.2f)
                }
            }
        }
        val r = size.minDimension.coerceAtLeast(1f) * .88f
        val left = Brush.radialGradient(listOf(period.primary.copy(alpha = .18f), period.primary.copy(alpha = 0f)),
            Offset(size.width * .04f, size.height * .34f), r)
        val right = Brush.radialGradient(listOf(period.secondary.copy(alpha = .16f), period.secondary.copy(alpha = 0f)),
            Offset(size.width * .96f, size.height * .19f), r)
        onDrawWithContent {
            drawContent()
            if (progress > 0f) {
                val strength = progress * if (dark) .28f else 1f
                drawRect(left, alpha = strength)
                drawRect(right, alpha = strength)
            }
        }
    }) {
        wallpaper?.let {
            Image(it, contentDescription = null, modifier = Modifier.fillMaxSize()
                .graphicsLayer { alpha = .21f + .71f * progress }, contentScale = ContentScale.Crop)
        }
    }
}

internal class CandyMotion {
    private var target = Offset.Zero
    var offset = Offset.Zero
        private set
    private var velocity = Offset.Zero
    private val hits = ArrayList<Float>()
    private var combo = 0
    private var lastTap = -1000f
    private var spinStart = -1000f

    fun follow(distance: Offset) {
        target = Offset(tanh(distance.x / 130f), tanh(distance.y / 130f)) * 17f
    }

    fun advance(deltaMs: Float, time: Float) {
        var remaining = deltaMs / 1000f
        while (remaining > 0f) {
            val dt = min(remaining, 1f / 120f)
            velocity += ((target - offset) * 225f - velocity * 24f) * dt
            offset += velocity * dt
            remaining -= dt
        }
        hits.removeAll { time - it >= 820f }
    }

    fun hit(time: Float) { hits.add(time) }

    fun tap(time: Float): Boolean {
        combo = if (time - lastTap < 490f) combo + 1 else 1
        lastTap = time
        if (combo < 3) return false
        combo = 0
        if (time - spinStart < 760f) return false
        spinStart = time
        return true
    }

    fun pose(time: Float, width: Float): CrystalPose {
        val spin = ((time - spinStart) / 760f).coerceIn(0f, 1f)
        return crystalPose(time, width, hits, if (spin < 1f) 360f * spin * spin * (3f - 2f * spin) else 0f)
    }
}

internal data class CrystalPose(val dy: Float, val tilt: Float, val sx: Float, val sy: Float)

internal fun crystalPose(time: Float, width: Float, hits: List<Float>, spin: Float = 0f): CrystalPose {
    val hover = (1f - cos((time % 4800f) * (2 * PI / 4800).toFloat())) * .5f
    fun pulse(age: Float, start: Float, peak: Float, end: Float): Float {
        if (age <= start || age >= end) return 0f
        val p = if (age < peak) (age - start) / (peak - start) else (end - age) / (end - peak)
        return p * p * (3f - 2f * p)
    }
    var press = 0f
    var lift = 0f
    for (i in hits.indices) {
        val age = time - hits[i]
        press += pulse(age, 0f, 197f, 435f)
        lift += pulse(age, 197f, 435f, 820f)
    }
    press = tanh(press)
    lift = tanh(lift)
    val amplitude = (width / 86f).coerceIn(0f, 1f)
    return CrystalPose(
        (-8f * hover + 6f * press - 14f * lift) * amplitude,
        2f * hover - 7f * press + 6f * lift + spin,
        1f + .1f * press - .04f * lift, 1f - .08f * press + .05f * lift,
    )
}

// Reuse the star field's dp coordinates. Reduce decoration when the keyboard takes space.
internal fun DrawScope.crystalOrbits(center: Offset, width: Float, fieldWidth: Float, fieldHeight: Float, time: Float, period: HomePeriod) {
    val r = min(width * 1.22f, min(fieldWidth * .38f, min(center.y - 5f, (fieldHeight - center.y) * .42f)))
    if (r < width * .76f || width < 36f || fieldHeight < 310f) return
    val blue = period.primary
    val violet = period.secondary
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
