package io.github.jackwener.dsh.feature.startup

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.PathMeasure
import android.graphics.PorterDuff
import androidx.core.content.ContextCompat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas as GraphicsCanvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntSize
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.withTimeoutOrNull

/** Optional hand-off to the actual empty-home crystal; other destinations simply receive the reveal. */
internal class StartupMascotHandoff {
    var elapsed by mutableFloatStateOf(0f)
    var bounds by mutableStateOf<Rect?>(null)
        private set
    private var owner: Any? = null

    fun setBounds(owner: Any, bounds: Rect) {
        this.owner = owner
        this.bounds = bounds.takeIf { it.width > 0f && it.height > 0f }
    }

    fun clear(owner: Any) {
        if (this.owner === owner) { this.owner = null; bounds = null }
    }

    val homeAlpha: Float get() = startupEase(startupSpan(elapsed, 2290f, STARTUP_DURATION_MS))
}

internal val LocalStartupMascotHandoff = staticCompositionLocalOf<StartupMascotHandoff?> { null }

/**
 * A short, dismissible visual overlay above the existing navigation host. No WebView, extra
 * loading activity or dependency. The real UI and engine are already starting underneath it.
 */
@Composable
internal fun StartupSplash(handoff: StartupMascotHandoff, onDismiss: () -> Unit) {
    val colors = Dsh.colors
    val context = LocalContext.current
    // Rasterize the existing vector once. Scaling a single ~1 MiB texture avoids
    // creating a new vector raster cache at every size during the formation.
    val mascot = remember(context) {
        Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).also { bitmap ->
            ContextCompat.getDrawable(context, R.drawable.sugar_mascot)?.mutate()?.apply {
                setBounds(0, 0, bitmap.width, bitmap.height)
                draw(AndroidCanvas(bitmap))
            }
        }.asImageBitmap()
    }
    val scene = remember { StartupScene() }
    val buffer = remember { StartupRenderBuffer() }
    val dismiss by rememberUpdatedState(onDismiss)
    BackHandler { dismiss() }
    LaunchedEffect(handoff) {
        // Also expire if a device fails to deliver frame callbacks promptly.
        withTimeoutOrNull(STARTUP_DURATION_MS.toLong() + 500L) {
            val start = withFrameMillis { it }
            while (handoff.elapsed < STARTUP_DURATION_MS) {
                val elapsed = withFrameMillis { (it - start).toFloat().coerceIn(0f, STARTUP_DURATION_MS) }
                // Cap software composition at approximately 30 fps, preserving wall-clock time.
                if (elapsed - handoff.elapsed >= 32f || elapsed == STARTUP_DURATION_MS) handoff.elapsed = elapsed
            }
        }
        dismiss()
    }
    Canvas(Modifier.fillMaxSize().clearAndSetSemantics { }
        .pointerInput(Unit) {
            awaitEachGesture {
                // The first touch skips the overlay; don't wait for release or forward
                // this gesture to a potentially destructive control behind the splash.
                awaitFirstDown(requireUnconsumed = false).consume()
                dismiss()
            }
        }) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val frame = startupFrame(handoff.elapsed)
        val raster = buffer.render(this, frame, scene, mascot, handoff.bounds, colors.bgBase, colors.isDark)
        drawImage(raster, dstSize = IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1)),
            filterQuality = FilterQuality.Medium)
    }
}

/** Bounded software composition avoids fragile native GPU paths for temporary splash effects. */
private class StartupRenderBuffer {
    private data class Surface(val bitmap: Bitmap) {
        val androidCanvas = AndroidCanvas(bitmap)
        val image = bitmap.asImageBitmap()
        val canvas = GraphicsCanvas(image)
    }
    private var surfaces = emptyList<Surface>()
    private var next = 0
    private val scope = CanvasDrawScope()

    fun render(
        destination: DrawScope, frame: StartupFrame, scene: StartupScene, mascot: ImageBitmap,
        anchor: Rect?, background: Color, dark: Boolean,
    ): ImageBitmap {
        val size = destination.size
        val factor = min(1f, min(600f / size.width, 1100f / size.height))
        val width = (size.width * factor).roundToInt().coerceAtLeast(1)
        val height = (size.height * factor).roundToInt().coerceAtLeast(1)
        if (surfaces.firstOrNull()?.let { it.bitmap.width == width && it.bitmap.height == height } != true) {
            surfaces = List(2) { Surface(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)) }
            next = 0
        }
        val surface = surfaces[next]
        next = (next + 1) % surfaces.size
        surface.androidCanvas.drawColor(android.graphics.Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val sx = width / size.width
        val sy = height / size.height
        val target = anchor?.let { Rect(it.left * sx, it.top * sy, it.right * sx, it.bottom * sy) }
        scope.draw(destination, destination.layoutDirection, surface.canvas, Size(width.toFloat(), height.toFloat())) {
            drawStartupFrame(frame, scene, mascot, target, background, dark)
        }
        return surface.image
    }
}

private fun DrawScope.drawStartupFrame(
    frame: StartupFrame, scene: StartupScene, mascot: ImageBitmap, target: Rect?, background: Color, dark: Boolean,
) {
        val origin = Offset(size.width * .5f, size.height * .48f)
        val unit = min(size.width / 390f, size.height / 844f)
        val logoSize = min(size.width * .43f, size.height * .30f)
        val radius = (hypot(size.width * .5f, size.height * .52f) + 2f) * frame.reveal
        val glowRadius = min(size.height * .235f, size.width * .62f) * frame.auraScale
        val auraColor = if (dark) Color(0xFF438BED) else Color(0xFFB8DDFF)
        if (frame.elapsed >= 1100f) scene.prepare(size)

        // Cut a genuinely transparent opening into the splash, so the live UI is visible inside it.
        val splash: DrawScope.() -> Unit = {
            drawRect(background)
            if (glowRadius > 0f && frame.auraAlpha > 0f) {
                drawCircle(
                    Brush.radialGradient(listOf(auraColor.copy(alpha = frame.auraAlpha * .65f),
                        auraColor.copy(alpha = frame.auraAlpha * .20f), Color.Transparent), origin, glowRadius),
                    radius = glowRadius, center = origin,
                )
            }
            scene.drawCircuits(this, frame.elapsed, unit)
            scene.drawParticles(this, frame, origin, unit)
        }
        if (radius > 0f) {
            scene.hole.reset()
            scene.hole.addOval(Rect(origin.x - radius, origin.y - radius, origin.x + radius, origin.y + radius))
            clipPath(scene.hole, ClipOp.Difference, block = splash)
            val edge = sin(PI * startupSpan(frame.elapsed, STARTUP_REVEAL_MS, 2390f)).toFloat().coerceIn(0f, 1f)
            if (edge > 0f) {
                drawCircle(Color(0xFF8BC6FC).copy(alpha = edge * .16f), radius, origin, style = Stroke(5f * unit))
                drawCircle(Color(0xFF8BC6FC).copy(alpha = edge * .46f), radius, origin, style = Stroke(unit))
            }
        } else splash()

        // The homepage uses the cropped 188×170 view of this exact 256×256 crystal asset.
        val targetSize = target?.width?.times(256f / 188f) ?: logoSize * .77f
        val targetCenter = if (target != null) target.center - Offset(0f, targetSize * 11f / 256f) else origin
        val center = origin + (targetCenter - origin) * frame.reveal + Offset(0f, frame.dy * unit)
        val paintedSize = startupMix(logoSize * frame.scale, targetSize, frame.reveal)
        val alpha = frame.mascotAlpha * (1f - if (target != null) frame.handoffAlpha else frame.reveal)
        if (paintedSize > 0f && alpha > 0f) {
            translate(center.x - paintedSize / 2f, center.y - paintedSize / 2f) {
                val pivot = Offset(paintedSize / 2f, paintedSize / 2f)
                rotate(frame.rotation, pivot) {
                    scale(cos(frame.yaw * PI / 180.0).toFloat(), 1f, pivot) {
                        val pixels = paintedSize.roundToInt().coerceAtLeast(1)
                        drawImage(mascot, dstSize = IntSize(pixels, pixels), alpha = alpha)
                        val shimmer = startupSpan(frame.elapsed, 1070f, 1560f)
                        val sheen = sin(PI * shimmer).toFloat() * .28f
                        if (sheen > 0f) scale(paintedSize / 256f, paintedSize / 256f, Offset.Zero) {
                            clipPath(scene.outline) {
                                val x = startupMix(-20f, 284f, shimmer)
                                drawRect(Brush.linearGradient(listOf(Color.Transparent, Color.White.copy(alpha = sheen), Color.Transparent),
                                    start = Offset(x - 32f, 80f), end = Offset(x + 32f, 148f)), size = Size(256f, 256f))
                            }
                        }
                    }
                }
            }
        }
}

private data class Route(val points: List<Offset>, val color: Color, val delay: Float)
private fun route(color: Long, delay: Float, vararg coordinates: Int) = Route(
    coordinates.asList().chunked(2).map { Offset(it[0].toFloat(), it[1].toFloat()) }, Color(color), delay,
)

// The eight original V9 routes. Coordinates use the preview's 390×844 reference viewport.
private val routes = listOf(
    route(0xFF429FF4, 12f, 195,405, 151,361, 151,301, 105,255, 105,137, 53,85, 53,-4),
    route(0xFF8D83E9, 94f, 195,405, 241,359, 241,302, 287,256, 287,173, 347,113, 347,-4),
    route(0xFF5EB9EF, 42f, 195,405, 146,356, 63,356, 20,313, -5,313),
    route(0xFF47BEBC, 0f, 195,405, 125,405, 88,442, -5,442),
    route(0xFF62C8D8, 67f, 195,405, 147,453, 147,539, 85,601, 85,708, 32,761, 32,848),
    route(0xFF897EED, 102f, 195,405, 243,453, 243,541, 298,596, 298,699, 347,748, 347,848),
    route(0xFF489EF2, 18f, 195,405, 257,405, 299,363, 395,363),
    route(0xFF5CB9E1, 77f, 195,405, 259,469, 333,469, 395,531),
)

private class CircuitPath(val route: Route, size: Size) {
    private val full = Path().apply {
        route.points.forEachIndexed { index, p ->
            val x = p.x / 390f * size.width
            val y = p.y / 844f * size.height
            if (index == 0) moveTo(x, y) else lineTo(x, y)
        }
    }
    val measure = PathMeasure(full.asAndroidPath(), false)
    val body = Path()
    val tip = Path()
    val xy = FloatArray(2)

    fun positionAt(distance: Float): Offset {
        measure.getPosTan(distance, xy, null)
        return Offset(xy[0], xy[1])
    }
}

private class StartupScene {
    val hole = Path()
    val outline = PathParser().parsePathString("M99.2,80.3 L46.8,171.7 C27.6,205.2 37.3,222.0 76.0,222.0 L180.0,222.0 C218.7,222.0 228.4,205.2 209.2,171.7 L156.8,80.3 C137.6,46.8 118.4,46.8 99.2,80.3Z").toPath()
    private var viewport = Size.Zero
    private var circuits = emptyList<CircuitPath>()

    fun prepare(size: Size) {
        if (viewport != size) { viewport = size; circuits = routes.map { CircuitPath(it, size) } }
    }

    fun drawCircuits(scope: DrawScope, elapsed: Float, unit: Float) = with(scope) {
        for (c in circuits) {
            val frame = startupCircuitFrame(elapsed, c.route.delay)
            if (frame.alpha <= 0f || frame.progress <= 0f) continue
            val end = c.measure.length * frame.progress
            val start = (end - 66f * unit).coerceAtLeast(0f)
            c.body.reset()
            c.measure.getSegment(0f, end, c.body.asAndroidPath(), true)
            drawPath(c.body, c.route.color, alpha = frame.alpha, style = Stroke(1.35f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round))
            if (frame.light <= 0f || end <= start) continue
            c.tip.reset()
            c.measure.getSegment(start, end, c.tip.asAndroidPath(), true)
            val tail = c.positionAt(start)
            val head = c.positionAt(end)
            val gradient = Brush.linearGradient(0f to Color.Transparent, .42f to c.route.color.copy(alpha = .24f),
                .83f to c.route.color.copy(alpha = .92f), 1f to Color(0xFFE9F9FF), start = tail, end = head)
            drawPath(c.tip, gradient, alpha = frame.light * .20f, style = Stroke(5.4f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(c.tip, gradient, alpha = frame.light * .34f, style = Stroke(3.2f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(c.tip, gradient, alpha = frame.light * .86f, style = Stroke(1.65f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawCircle(c.route.color, 3f * unit, head, alpha = frame.light * .18f)
            drawCircle(c.route.color, 1.75f * unit, head, alpha = frame.light)
            drawCircle(Color(0xFFF5FDFF), unit, head, alpha = frame.light)
        }
    }

    fun drawParticles(scope: DrawScope, frame: StartupFrame, origin: Offset, unit: Float) = with(scope) {
        if (frame.particleAlpha <= 0f) return@with
        val palette = listOf(Color(0xFF68C9F5), Color(0xFF67E3D0), Color(0xFFB1A2FF), Color(0xFFB7DFFF))
        repeat(12) { i ->
            val angle = (i * 137.508 - 45) * PI / 180 + frame.gather * .55f
            val distance = (55f + (i % 4) * 18f) * (1f - frame.gather) * unit
            val center = origin + Offset(cos(angle).toFloat() * distance, sin(angle).toFloat() * distance)
            val size = (if (i % 2 == 0) 3.5f else 2.5f) * (1f + (i % 3) * .12f) * unit
            val alpha = frame.particleAlpha * (.6f + .35f * (i % 3) / 2f)
            val color = palette[i % palette.size]
            drawCircle(color, size * 1.45f, center, alpha = alpha * .13f)
            drawCircle(color, size, center, alpha = alpha)
        }
    }
}
