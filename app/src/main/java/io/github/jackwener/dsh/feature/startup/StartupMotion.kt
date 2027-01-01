package io.github.jackwener.dsh.feature.startup

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.pow

/** One opportunity per process; recreation, deep links and reduced motion never replay it. */
internal class StartupLaunchGate {
    private val seen = AtomicBoolean(false)

    fun shouldPlay(restored: Boolean, normalLauncher: Boolean, animationsEnabled: Boolean): Boolean =
        !seen.getAndSet(true) && !restored && normalLauncher && animationsEnabled
}

internal const val STARTUP_DURATION_MS = 2500f
internal const val STARTUP_REVEAL_MS = 1730f
internal const val STARTUP_FRAME_INTERVAL_MS = 16f

internal fun startupSpan(t: Float, start: Float, end: Float): Float = ((t - start) / (end - start)).coerceIn(0f, 1f)
internal fun startupEase(x: Float): Float = x.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
internal fun startupOut(x: Float): Float = 1f - (1f - x.coerceIn(0f, 1f)).pow(3)
internal fun startupMix(a: Float, b: Float, p: Float): Float = a + (b - a) * p

internal data class StartupFrame(
    val elapsed: Float,
    val scale: Float,
    val dy: Float,
    val rotation: Float,
    val yaw: Float,
    val reveal: Float,
    val mascotAlpha: Float,
    val handoffAlpha: Float,
    val gather: Float,
    val particleAlpha: Float,
    val auraAlpha: Float,
    val auraScale: Float,
)

// The approved V9 preview's formation keyframes (milliseconds, scale, offset, roll, yaw).
private val formation = arrayOf(
    floatArrayOf(0f, .09f, 0f, -11f, 35f),
    floatArrayOf(267f, .19f, 3f, -12f, 29f),
    floatArrayOf(534f, .43f, 0f, -9f, 22f),
    floatArrayOf(894f, .88f, -6f, -5f, 9f),
    floatArrayOf(1120f, 1f, 0f, 0f, 0f),
)

internal fun startupFrame(elapsed: Float): StartupFrame {
    val t = elapsed.coerceIn(0f, STARTUP_DURATION_MS)
    val i = (1..formation.lastIndex).firstOrNull { t <= formation[it][0] } ?: formation.lastIndex
    val a = formation[i - 1]
    val b = formation[i]
    val p = startupEase(startupSpan(t, a[0], b[0]))
    val reveal = startupEase(startupSpan(t, STARTUP_REVEAL_MS, STARTUP_DURATION_MS))
    val launch = startupEase(startupSpan(t, 1090f, 1370f))
    return StartupFrame(
        elapsed = t,
        scale = startupMix(a[1], b[1], p) * (1f + .018f * launch * (1f - reveal)),
        dy = startupMix(a[2], b[2], p) * (1f - reveal),
        rotation = startupMix(a[3], b[3], p),
        yaw = startupMix(a[4], b[4], p),
        reveal = reveal,
        mascotAlpha = startupOut(startupSpan(t, 280f, 720f)),
        handoffAlpha = startupEase(startupSpan(t, 2290f, STARTUP_DURATION_MS)),
        gather = startupOut(startupSpan(t, 0f, 710f)),
        particleAlpha = startupEase(startupSpan(t, 0f, 200f)) * (1f - startupEase(startupSpan(t, 400f, 775f))),
        auraAlpha = startupEase(startupSpan(t, 0f, 425f)) * (1f - startupEase(startupSpan(t, 1650f, 2340f))) * .85f,
        auraScale = startupMix(.15f, 1.03f, startupOut(startupSpan(t, 0f, 1120f))) * (1f + .12f * launch * (1f - reveal)),
    )
}

internal data class CircuitFrame(val progress: Float, val alpha: Float, val light: Float)

internal fun startupCircuitFrame(t: Float, delay: Float): CircuitFrame {
    val start = 1100f + delay
    val end = start + 620f
    val alpha = startupEase(startupSpan(t, start, start + 65f)) * (1f - startupEase(startupSpan(t, 1790f, 2240f)))
    return CircuitFrame(
        startupEase(startupSpan(t, start, end)),
        alpha * .81f,
        alpha * (1f - startupEase(startupSpan(t, end - 40f, end + 100f))),
    )
}
