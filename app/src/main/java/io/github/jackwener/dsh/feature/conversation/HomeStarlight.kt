package io.github.jackwener.dsh.feature.conversation

import android.graphics.PathMeasure
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.SessionEntity
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DshColors
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.SugarCandy
import io.github.jackwener.dsh.core.designsystem.SugarCandyMark
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.session.RowStatus
import io.github.jackwener.dsh.feature.startup.LocalStartupMascotHandoff
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

@Composable
internal fun HomeStarlight(
    recent: SessionEntity?, recentStatus: RowStatus, onOpen: (String) -> Unit,
    animateHome: Boolean = true, returning: Boolean = false,
    period: HomePeriod = rememberHomePeriod(), motionEnabled: Boolean = rememberHomeMotion(),
) {
    val scene = remember(period) { StarlightScene(period) }
    val handoff = LocalStartupMascotHandoff.current
    val handoffOwner = remember { Any() }
    DisposableEffect(handoff) { onDispose { handoff?.clear(handoffOwner) } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val motion = motionEnabled && handoff == null
    val revealHome = remember { animateHome && motionEnabled } && motionEnabled
    val playing = motion && animateHome && androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(scene, lifecycle, playing) {
        // Don't animate two full-screen particle fields simultaneously during startup.
        if (playing) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var previous = withFrameMillis { it }
            while (true) withFrameMillis {
                scene.advance((it - previous).coerceIn(0L, 50L).toFloat())
                previous = it
            }
        }
    }
    val greetingPool = period.greetings(recent != null, returning, recentStatus)
    val greetings = stringArrayResource(greetingPool)
    val choice = rememberSaveable(greetingPool) { Random.nextInt() }
    val greeting = greetings[choice.mod(greetings.size)]
    val colors = homeColors(period)
    val pixelsPerDp = LocalDensity.current.density
    val geometry = remember(scene) { StarlightLayout() }
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds().onGloballyPositioned { geometry.field = it }
        .pointerInput(scene, playing) {
            if (!playing) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val hub = geometry.hub(density) ?: return@awaitEachGesture
                val width = (geometry.candy ?: return@awaitEachGesture).size.width / density
                scene.dragged = false
                try {
                    scene.candy.follow(down.position / density - hub)
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                        if (change.id != down.id) break
                        if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) scene.dragged = true
                        scene.candy.follow(change.position / density - hub)
                        val event = awaitPointerEvent(PointerEventPass.Final).changes.singleOrNull() ?: break
                        if (event.isConsumed) break
                        if (event.changedToUpIgnoreConsumed()) {
                            if (!scene.dragged) scene.touch(event.position / density, hub, width)
                            break
                        }
                    }
                } finally {
                    scene.candy.follow(Offset.Zero)
                }
            }
        }) {
        val compact = maxHeight < 310.dp
        val available = (maxWidth - 24.dp).value * pixelsPerDp
        val mascotWidth = minOf((maxWidth * .22f).coerceIn(76.dp, 98.dp), maxHeight * .29f)
        val paintedHeight = mascotWidth * (170f / 188f)
        Canvas(Modifier.fillMaxSize().graphicsLayer {
            val spread = if (revealHome) scene.spread else 1f
            alpha = spread
            scaleX = .55f + .45f * spread
            scaleY = scaleX
        }) {
            val width = size.width / density
            val height = size.height / density
            val center = geometry.hub(density) ?: Offset(width * .5f, height * .44f)
            scale(density, density, pivot = Offset.Zero) {
                scene.draw(this, width, height, center, mascotWidth.value, colors.isDark)
            }
        }
        // The vertical layout keeps the greeting and resume action out of the particle field.
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.weight(if (compact) .42f else .73f))
            val ripple = stringResource(R.string.starlight_ripple)
            Box(Modifier.size(width = maxOf(48.dp, mascotWidth), height = maxOf(48.dp, paintedHeight))
                .onGloballyPositioned { geometry.candy = it }
                .clickable(interactionSource = null, indication = null, onClickLabel = ripple, role = Role.Button) {
                    if (playing && !scene.dragged) geometry.hub(pixelsPerDp)?.let { point ->
                        scene.tap(point, mascotWidth.value)
                    }
                }, contentAlignment = Alignment.Center) {
                Image(painterResource(R.drawable.starlight_candy), stringResource(R.string.starlight_candy),
                    Modifier.size(mascotWidth, paintedHeight)
                        .onGloballyPositioned { handoff?.setBounds(handoffOwner, it.boundsInRoot()) }
                        .graphicsLayer {
                            val pose = if (motion) scene.pose(mascotWidth.value) else null
                            scaleX = pose?.sx ?: 1f
                            scaleY = pose?.sy ?: 1f
                            val shift = if (motion) scene.candy.offset else Offset.Zero
                            translationX = shift.x * density
                            translationY = (shift.y + (pose?.dy ?: 0f)) * density
                            rotationX = -shift.y * .72f
                            rotationY = shift.x * .78f
                            rotationZ = (pose?.tilt ?: 0f) + shift.x * .34f
                            alpha = (handoff?.homeAlpha ?: 1f) * (if (colors.isDark) .82f else 1f)
                        })
            }
            Spacer(Modifier.weight(if (compact) .58f else .49f))
            val style = if (compact) DshType.xl24 else DshType.display30
            val single = rememberTextMeasurer().measure(greeting, style.copy(fontSize = 21.sp),
                softWrap = false).size.width <= available
            val text = if (!single && greeting.indexOf('，') >= 2) greeting.replace("，", "，\n") else greeting
            BasicText(text, Modifier.graphicsLayer {
                val reveal = if (revealHome) scene.greetingAlpha else 1f
                alpha = reveal
                translationY = (1f - reveal) * 8.dp.toPx()
            }, style = style.copy(color = colors.labelPrimary, textAlign = TextAlign.Center, lineBreak = LineBreak.Heading),
                autoSize = TextAutoSize.StepBased(minFontSize = 16.sp, maxFontSize = if (single) style.fontSize else 21.sp),
                maxLines = if (single) 1 else 2)
            recent?.let { session ->
                val mark = when (recentStatus) {
                    RowStatus.Running -> SugarCandy.Tool
                    RowStatus.Approval, RowStatus.Question -> SugarCandy.Confirm
                    RowStatus.Idle -> SugarCandy.Done
                }
                val label = stringResource(when (recentStatus) {
                    RowStatus.Running -> R.string.reply_process_running
                    RowStatus.Approval, RowStatus.Question -> R.string.sugar_activity_attention
                    RowStatus.Idle -> R.string.sugar_home_continue
                })
                ResumeTaskRow("$label · ${session.title}", mark, colors,
                    modifier = Modifier.graphicsLayer {
                        alpha = if (revealHome) scene.rowAlpha else 1f
                    }.padding(top = if (compact) 6.dp else 14.dp).widthIn(max = 360.dp)) {
                    onOpen(session.id)
                }
            }
            Spacer(Modifier.weight(if (compact) .04f else .12f))
        }
    }
}

private class StarlightLayout {
    var field: LayoutCoordinates? = null
    var candy: LayoutCoordinates? = null

    fun hub(density: Float): Offset? {
        val source = candy?.takeIf { it.isAttached } ?: return null
        val target = field?.takeIf { it.isAttached } ?: return null
        return target.localPositionOf(source, Offset(source.size.width / 2f, source.size.height / 2f)) / density
    }
}

@Composable
private fun ResumeTaskRow(title: String, mark: SugarCandy, colors: DshColors, modifier: Modifier, onClick: () -> Unit) {
    Row(modifier.background(colors.bgLayer1, Radius.lg).border(Hairline, colors.borderL1, Radius.lg)
        .pressable(onClick, shape = Radius.lg, onClickLabel = title)
        .heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SugarCandyMark(mark, 18.dp)
        Text(title, Modifier.weight(1f, fill = false), style = DshType.s14m, color = colors.labelPrimary,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        DIcon(R.drawable.dsw_chevron_right_outline, tint = colors.labelSecondary)
    }
}

private class StarlightScene(private val period: HomePeriod) {
    private val random = Random.Default
    // Same outline and view box as starlight_candy.xml. Sample it once in vector coordinates.
    private val outline = PathMeasure(PathParser().parsePathString(CandyOutline).toPath().asAndroidPath(), true).let { measure ->
        val position = FloatArray(2)
        List(120) { index ->
            measure.getPosTan(measure.length * index / 120f, position, null)
            Offset(position[0] - 128f, position[1] - 139f) / 188f
        }
    }
    private var time by mutableFloatStateOf(0f)
    private var cachedRadius = 0f
    private lateinit var aura: Brush
    private val stars = List(40) { Star(it).apply { reset(0f, initial = true) } }
    private val waves = ArrayList<Wave>(6)
    private val crests = ArrayList<Crest>(12)
    private val apps = ArrayList<App>(3)
    private var previousApp = -1
    private var previousStar = -1
    val candy = CandyMotion()
    var dragged = false
    val spread get() = smooth(time, 0f, 640f)
    val greetingAlpha get() = smooth(time, 40f, 330f)
    val rowAlpha get() = smooth(time, 120f, 410f)

    fun pose(width: Float) = candy.pose(time, width)

    fun advance(delta: Float) {
        time += delta
        candy.advance(delta, time)
    }

    fun tap(hub: Offset, width: Float) {
        val burst = candy.tap(time)
        touch(hub + candy.offset, hub, width, burst)
    }

    fun touch(point: Offset, hub: Offset, width: Float, burst: Boolean = false) {
        if (width <= 0f) return
        if (waves.size >= 6) waves.removeAt(0)
        val local = (point - hub - candy.offset) / width
        var inside = false
        var distance = Float.POSITIVE_INFINITY
        var previous = outline.last()
        for (current in outline) {
            if ((previous.y > local.y) != (current.y > local.y) &&
                local.x < (current.x - previous.x) * (local.y - previous.y) / (current.y - previous.y) + previous.x) {
                inside = !inside
            }
            distance = min(distance, (current - local).getDistance())
            previous = current
        }
        waves += Wave(point, if (inside) 0f else distance * width, time, burst)
    }

    fun draw(scope: DrawScope, width: Float, height: Float, hub: Offset, candyWidth: Float, night: Boolean) = with(scope) {
        val t = time
        apps.removeAll { app ->
            (t - app.start >= 2240f).also { expired -> if (expired) stars[app.star].start += 2240f }
        }
        val auraRadius = min(width * .41f, candyWidth * 1.85f)
        val center = hub + candy.offset * .4f
        if (auraRadius > 0f) {
            if (auraRadius != cachedRadius) {
                cachedRadius = auraRadius
                aura = Brush.radialGradient(AuraColors, Offset.Zero, auraRadius)
            }
            translate(center.x, center.y) { drawCircle(aura, auraRadius, Offset.Zero) }
        }
        crystalOrbits(center, candyWidth, width, height, t, period)
        crests.clear()
        val iterator = waves.iterator()
        while (iterator.hasNext()) {
            val wave = iterator.next()
            val age = t - wave.start
            if (wave.burst && age < 950f) {
                val phase = age / 950f
                val fade = 1f - phase
                val radius = 36f + 145f * (1f - fade * fade * fade)
                for (i in 0 until 36) {
                    val a = i * (PI / 18).toFloat() + phase * .39f
                    val ray = Offset(cos(a), sin(a)) * (radius * (.6f + .38f * abs(sin(i * 19f))))
                    drawCircle(period.stars[i % 3], if (i % 3 == 0) 3f else 1.6f,
                        wave.origin + ray + Offset(0f, phase * phase * 22f), alpha = fade)
                }
            }
            val end = maxOf(260f, wave.hit + 155f)
            if (!wave.arrived && radius(age) >= wave.hit) {
                wave.arrived = true
                reveal(t, width, height, hub, candyWidth)
            }
            for (i in 0..1) {
                val elapsed = age - i * 170f
                if (elapsed <= 0f) continue
                val radius = radius(elapsed)
                val strength = smooth(elapsed, 0f, 80f) * (1f - smooth(radius, maxOf(55f, wave.hit - 34f), end)) *
                    if (i == 0) 1f else .43f
                if (strength <= 0f) continue
                drawRipple(wave.origin, radius, if (night) strength * .32f else strength)
                crests += Crest(wave.origin, radius, strength)
            }
            if (age > 170f && radius(age - 170f) >= end) iterator.remove()
        }
        for (star in stars) {
            val app = apps.firstOrNull { it.star == star.index }
            if (app == null && t >= star.start + star.life) star.reset(t)
            val appAge = t - (app?.start ?: t)
            val phase = star.phaseAt(app?.start ?: t)
            val twinkle = .59f + .41f * (.5f + .5f * sin(phase * 2.35f))
            val glow = if (app != null) smooth(appAge, 0f, 68f) * (1f - smooth(appAge, 110f, 400f)) else 0f
            val covered = if (app != null) smooth(appAge, 120f, 425f) * (1f - smooth(appAge, 1810f, 2240f)) else 0f
            val alpha = (star.alpha * fade(star, app?.start ?: t) * twinkle + glow * .73f).coerceIn(0f, 1f) * (1f - covered) * (if (night) .58f else 1f)
            if (alpha <= 0f) continue
            val point = app?.position ?: displace(star.position(t, width, height, hub, candyWidth))
            val radius = star.radius * (.86f + .14f * twinkle + glow * .83f)
            val tint = period.stars[star.color]
            if (star.bright) {
                drawCircle(tint, radius * 1.9f, point, alpha = alpha * .11f)
                drawCircle(tint, radius * 1.35f, point, alpha = alpha * .15f)
            }
            if (star.index < 6 || glow > .15f) {
                drawLine(tint, point - Offset(radius * 1.7f, 0f), point + Offset(radius * 1.7f, 0f), .65f, StrokeCap.Round, alpha = alpha * .66f)
                drawLine(tint, point - Offset(0f, radius * 2.15f), point + Offset(0f, radius * 2.15f), .65f, StrokeCap.Round, alpha = alpha * .66f)
                drawCircle(Color.White, radius * .48f, point, alpha = alpha)
            } else drawCircle(tint, radius, point, alpha = alpha)
        }
        apps.forEach { app -> drawApp(app, t) }
    }

    private fun DrawScope.drawRipple(origin: Offset, radius: Float, strength: Float) {
        val band = 4.2f + min(1.8f, radius * .008f)
        val outer = radius + band
        val inner = (radius - band).coerceAtLeast(0f) / outer
        fun stop(fraction: Float) = inner + (1f - inner) * fraction
        val brush = Brush.radialGradient(
            inner to Color.Transparent,
            stop(.28f) to Color(0xFF4977B9).copy(alpha = .15f * strength),
            stop(.48f) to Color(0xFF5B8CCC).copy(alpha = .035f * strength),
            stop(.66f) to Color.White.copy(alpha = .54f * strength),
            1f to Color.White.copy(alpha = 0f), center = origin, radius = outer,
        )
        drawCircle(brush, outer, origin)
    }

    private fun DrawScope.drawApp(app: App, time: Float) {
        val age = time - app.start
        val alpha = smooth(age, 75f, 430f) * (1f - smooth(age, 1510f, 2160f))
        if (alpha <= 0f) return
        val badge = Badges[app.badge]
        translate(app.position.x, app.position.y) {
            scale(.23f + .77f * alpha, pivot = Offset.Zero) {
                drawCircle(badge.color, 18f, Offset.Zero, alpha = .15f * alpha)
                drawRoundRect(badge.color, Offset(-14f, -14f), Size(28f, 28f), CornerRadius(8f), alpha = alpha)
                drawRoundRect(Color.White, Offset(-13.5f, -13.5f), Size(27f, 27f), CornerRadius(7.5f), style = Stroke(1f), alpha = .55f * alpha)
                translate(-12f, -12f) {
                    scale(.66f, pivot = Offset(12f, 12f)) {
                        drawPath(badge.path, Color.White, alpha = alpha, style = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                }
            }
        }
    }

    private fun displace(point: Offset): Offset {
        var shift = Offset.Zero
        for (crest in crests) {
            val vector = point - crest.origin
            val length = vector.getDistance()
            if (length < 1f) continue
            val diff = (length - crest.radius) / 8f
            if (abs(diff) <= 2.5f) shift += vector * (-4.6f * crest.strength * diff * exp(-diff * diff) / length)
        }
        return point + shift
    }

    private fun reveal(time: Float, width: Float, height: Float, hub: Offset, candyWidth: Float) {
        val free = stars.filter { it.bright && it.index != previousStar && apps.none { app -> app.star == it.index } }
        val star = free.filter { fade(it, time) > .68f }.ifEmpty { free }.random(random)
        val badge = Badges.indices.filter { it != previousApp }.random(random)
        if (apps.size >= 3) apps.removeAt(0).also { stars[it.star].start += time - it.start }
        apps += App(star.index, badge, star.position(time, width, height, hub, candyWidth), time)
        candy.hit(time)
        previousApp = badge
        previousStar = star.index
    }

    private fun radius(age: Float) = age * .239f + 14f * (1f - exp(-age / 165f))

    private fun fade(star: Star, t: Float): Float {
        val age = t - star.start
        return smooth(age, 0f, 820f) * (1f - smooth(age, star.life - 1300f, star.life))
    }

    private inner class Star(val index: Int) {
        val bright = index < 12
        var start = 0f
        var life = 0f
        var radius = 0f
        var color = 0
        var alpha = 0f
        private var phase = 0f
        private var verticalPhase = 0f
        private var depth = 0f
        private var u = 0f
        private var v = 0f
        private var drift = 0f

        fun reset(time: Float, initial: Boolean = false) {
            u = random.between(.09f, .32f)
            v = random.between(-.50f, .50f)
            life = random.between(3600f, 7400f)
            start = time + if (initial) -random.between(.18f, .82f) * life else random.between(120f, 720f)
            depth = random.between(.35f, 1f)
            phase = random.between(0f, (PI * 2).toFloat())
            verticalPhase = random.between(0f, (PI * 2).toFloat())
            drift = random.between(-.005f, .005f)
            radius = if (bright) random.between(1.35f, 2.35f) else random.between(.60f, 1.45f)
            color = random.nextInt(period.stars.size)
            alpha = if (bright) random.between(.70f, .98f) else random.between(.37f, .74f)
        }

        private fun elapsed(t: Float) = (t - start).coerceAtLeast(0f) / 1000f
        fun phaseAt(t: Float) = phase + elapsed(t) * (.42f + depth * .49f)

        fun position(t: Float, width: Float, height: Float, hub: Offset, candyWidth: Float): Offset {
            val elapsed = elapsed(t)
            val sway = (sin(phaseAt(t)) - sin(phase)) * .029f * depth
            val near = min(20f, width * .12f)
            val far = min(width * .34f, width * .5f - candyWidth * .5f - 19f).coerceAtLeast(near)
            val x = bounce((u + elapsed * drift + sway) * width, near, far)
            val span = min(height * .39f, 224f)
            val yDrift = (cos(verticalPhase + elapsed * (.31f + .36f * depth)) - cos(verticalPhase)) * 14f * depth
            val y = bounce(v * span + yDrift, -.58f * span, .58f * span)
            return Offset(if (index % 2 == 0) x else width - x, hub.y + y) + candy.offset * (.35f + depth * .7f)
        }
    }

    private data class Wave(val origin: Offset, val hit: Float, val start: Float, val burst: Boolean, var arrived: Boolean = false)
    private data class Crest(val origin: Offset, val radius: Float, val strength: Float)
    private data class App(val star: Int, val badge: Int, val position: Offset, val start: Float)
}

private fun smooth(value: Float, from: Float, to: Float): Float {
    val x = ((value - from) / (to - from)).coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

private fun bounce(value: Float, low: Float, high: Float): Float =
    (when { value < low -> 2f * low - value; value > high -> 2f * high - value; else -> value }).coerceIn(low, high)

private fun Random.between(low: Float, high: Float) = low + (high - low) * nextFloat()

private const val CandyOutline = "M99.2 80.3L46.8 171.7C27.6 205.2 37.3 222 76 222H180C218.7 222 228.4 205.2 209.2 171.7L156.8 80.3C137.6 46.8 118.4 46.8 99.2 80.3Z"
private val AuraColors = listOf(Color(0x28AACFFE), Color(0x14C4D6FD), Color(0x00C4D6FD))
private class Badge(color: Long, data: String) {
    val color = Color(color)
    val path = PathParser().parsePathString(data).toPath()
}
private val Badges = listOf(
    Badge(0xFF28B279, "M3 4H16V13H8L4 16V13H3ZM17 9H21V18H19V21L15 18H10V15"),
    Badge(0xFF5599F1, "M3 6H21V18H3ZM4 7L12 13L20 7"),
    Badge(0xFFED747A, "M4 6H20V19H4ZM4 10H20M8 4V8M16 4V8M9 14H10M14 14H15"),
    Badge(0xFF9A77E2, "M3.5 3.5H20.5V20.5H3.5ZM5 17L10 12L13 15L16 11L19 14M7 8H9"),
    Badge(0xFF2DB2AE, "M19 10C19 15 12 21 12 21S5 15 5 10A7 7 0 0 1 19 10ZM14 10A2 2 0 1 1 10 10A2 2 0 0 1 14 10Z"),
    Badge(0xFFEC7FAA, "M9 17V7L19 4V14M9 10L19 7M9 17C9 20 4 21 4 18C4 16 9 15 9 17ZM19 14C19 17 14 18 14 15C14 13 19 12 19 14Z"),
    Badge(0xFF657EE9, "M20 12A8 8 0 1 1 4 12A8 8 0 0 1 20 12ZM16 8L13.5 13.5L8 16L10.5 10.5Z"),
    Badge(0xFFE09B49, "M5 4H19V20H5ZM8 8H16M8 12H16M8 16H13"),
)
