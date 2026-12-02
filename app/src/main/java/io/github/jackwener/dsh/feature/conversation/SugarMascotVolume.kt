package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Draws the mascot at the given yaw and pitch in degrees, rotating about Y and then X. */
@Composable
internal fun SugarMascotVolume(
    palette: SugarMascotPalette,
    yaw: Float,
    pitch: Float,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier.size(96.dp)) {
        val extent = size.minDimension
        if (extent <= 0f || !yaw.isFinite() || !pitch.isFinite()) return@Canvas
        val unit = extent * .70f
        val origin = center + Offset(0f, extent * .05f)
        val yawRadians = (yaw % 360f) * DegreesToRadians
        val pitchRadians = (pitch % 360f) * DegreesToRadians
        val cosYaw = cos(yawRadians)
        val sinYaw = sin(yawRadians)
        val cosPitch = cos(pitchRadians)
        val sinPitch = sin(pitchRadians)

        val vertices = MascotVertices.map { vertex ->
            val x = vertex.x * cosYaw + vertex.z * sinYaw
            val z = vertex.z * cosYaw - vertex.x * sinYaw
            MascotPoint(x, vertex.y * cosPitch - z * sinPitch, vertex.y * sinPitch + z * cosPitch)
        }
        val projected = vertices.map { vertex ->
            val scale = unit * MascotCamera.z / (MascotCamera.z - vertex.z)
            origin + Offset(vertex.x * scale, -vertex.y * scale)
        }
        val silhouette = roundedMascotOutline(projected, unit * .16f)
        val cornerVisibility = FloatArray(vertices.size)
        val faces = MascotFaces.mapNotNull { (a, b, c) ->
            val first = vertices[a]
            val centroid = (first + vertices[b] + vertices[c]) * (1f / 3f)
            val normal = (vertices[b] - first).cross(vertices[c] - first).normalized()
            val view = (MascotCamera - centroid).normalized()
            val facing = normal.dot(view)
            if (facing <= 0f) return@mapNotNull null

            cornerVisibility[a] = maxOf(cornerVisibility[a], facing)
            cornerVisibility[b] = maxOf(cornerVisibility[b], facing)
            cornerVisibility[c] = maxOf(cornerVisibility[c], facing)
            val halfVector = (MascotLight + view).normalized()
            MascotFace(
                path = Path().apply {
                    moveTo(projected[a].x, projected[a].y)
                    lineTo(projected[b].x, projected[b].y)
                    lineTo(projected[c].x, projected[c].y)
                    close()
                },
                center = (projected[a] + projected[b] + projected[c]) / 3f,
                depth = centroid.z,
                diffuse = normal.dot(MascotLight).coerceIn(0f, 1f),
                specular = normal.dot(halfVector).coerceIn(0f, 1f).pow(12) * facing,
            )
        }.sortedBy { it.depth }

        drawPath(silhouette, palette.middle)
        clipPath(silhouette) {
            val lightAxis = Offset(.26f, .38f) * unit
            for (face in faces) {
                drawPath(
                    face.path,
                    Brush.linearGradient(
                        0f to lerp(palette.middle, palette.light, .25f + .75f * face.diffuse),
                        .52f to lerp(palette.deep, palette.middle, .42f + .48f * face.diffuse),
                        1f to palette.deep,
                        start = face.center - lightAxis,
                        end = face.center + lightAxis,
                    ),
                )
                drawPath(
                    face.path,
                    Brush.radialGradient(
                        0f to Color.White.copy(alpha = .48f * face.specular),
                        .48f to palette.light.copy(alpha = .17f * face.specular),
                        1f to palette.light.copy(alpha = 0f),
                        center = face.center - lightAxis * .35f,
                        radius = unit * .42f,
                    ),
                )
            }

            // Reflections track the visible corners as the body turns.
            val cornerTints = listOf(lerp(palette.light, Color.White, .55f), palette.top, palette.glint)
            for ((index, tint) in cornerTints.withIndex()) {
                val vertex = MascotGlassCorners[index]
                val opacity = (cornerVisibility[vertex] * 2.4f).coerceAtMost(1f)
                if (opacity <= 0f) continue
                val reflection = projected[vertex] * .82f + origin * .18f
                drawCircle(
                    Brush.radialGradient(
                        0f to tint.copy(alpha = .90f * opacity),
                        .52f to tint.copy(alpha = .55f * opacity),
                        1f to tint.copy(alpha = 0f),
                        center = reflection,
                        radius = unit * .27f,
                    ),
                    radius = unit * .27f,
                    center = reflection,
                )
            }
        }
        drawPath(
            silhouette,
            Brush.linearGradient(
                listOf(Color.White.copy(alpha = .78f), palette.light.copy(alpha = .30f), palette.glint.copy(alpha = .56f)),
                start = origin - Offset(unit * .36f, unit * .50f),
                end = origin + Offset(unit * .42f, unit * .42f),
            ),
            style = Stroke(width = extent * .009f),
        )
    }
}

private val DegreesToRadians = (PI / 180.0).toFloat()
private val MascotCamera = MascotPoint(0f, 0f, 3.6f)
private val MascotLight = MascotPoint(-.48f, .65f, .60f).normalized()

// Centered regular tetrahedron with unit edge lengths and outward face winding.
private val MascotVertices = listOf(
    MascotPoint(0f, .61237244f, 0f),
    MascotPoint(0f, -.20412415f, .57735027f),
    MascotPoint(-.5f, -.20412415f, -.28867513f),
    MascotPoint(.5f, -.20412415f, -.28867513f),
)
private val MascotFaces = listOf(Triple(0, 2, 1), Triple(0, 1, 3), Triple(0, 3, 2), Triple(1, 2, 3))
private val MascotGlassCorners = intArrayOf(0, 2, 3)

private data class MascotPoint(val x: Float, val y: Float, val z: Float) {
    operator fun plus(other: MascotPoint) = MascotPoint(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: MascotPoint) = MascotPoint(x - other.x, y - other.y, z - other.z)
    operator fun times(scale: Float) = MascotPoint(x * scale, y * scale, z * scale)

    fun dot(other: MascotPoint) = x * other.x + y * other.y + z * other.z
    fun cross(other: MascotPoint) = MascotPoint(
        y * other.z - z * other.y,
        z * other.x - x * other.z,
        x * other.y - y * other.x,
    )

    fun normalized() = this * (1f / sqrt(dot(this)))
}

private data class MascotFace(
    val path: Path,
    val center: Offset,
    val depth: Float,
    val diffuse: Float,
    val specular: Float,
)

private fun roundedMascotOutline(points: List<Offset>, cornerRadius: Float): Path {
    fun halfHull(ordered: List<Offset>): List<Offset> {
        val hull = mutableListOf<Offset>()
        for (point in ordered) {
            while (hull.size > 1) {
                val edge = hull.last() - hull[hull.lastIndex - 1]
                val next = point - hull.last()
                if (edge.x * next.y - edge.y * next.x > 0f) break
                hull.removeAt(hull.lastIndex)
            }
            hull.add(point)
        }
        return hull.dropLast(1)
    }

    val ordered = points.sortedWith(compareBy<Offset> { it.x }.thenBy { it.y })
    val hull = halfHull(ordered) + halfHull(ordered.asReversed())
    return Path().apply {
        for ((index, corner) in hull.withIndex()) {
            val incoming = hull[(index + hull.lastIndex) % hull.size] - corner
            val outgoing = hull[(index + 1) % hull.size] - corner
            val incomingLength = incoming.getDistance()
            val outgoingLength = outgoing.getDistance()
            val trim = minOf(cornerRadius, incomingLength * .44f, outgoingLength * .44f)
            val start = corner + incoming * (trim / incomingLength)
            val end = corner + outgoing * (trim / outgoingLength)
            val firstControl = start + (corner - start) * (2f / 3f)
            val secondControl = end + (corner - end) * (2f / 3f)
            if (index == 0) moveTo(start.x, start.y) else lineTo(start.x, start.y)
            cubicTo(firstControl.x, firstControl.y, secondControl.x, secondControl.y, end.x, end.y)
        }
        close()
    }
}
