package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.LocalReducedMotion
import kotlin.math.PI
import kotlin.math.sin

@Composable
internal fun SugarMascotMotion(size: Dp) {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("sugar_mascot", Context.MODE_PRIVATE) }
    var palette by remember(preferences) {
        val saved = preferences.getString(MascotPaletteKey, null)
        mutableStateOf(SugarMascotPalette.entries.firstOrNull { it.name == saved } ?: SugarMascotPalette.entries.first())
    }
    val reducedMotion = LocalReducedMotion.current
    val motion = remember { Animatable(MascotPose(), MascotPoseConverter) }
    LaunchedEffect(reducedMotion, palette) {
        motion.snapTo(MascotPose())
        if (!reducedMotion) motion.animateTo(MascotPose(yaw = 360f), MascotSequence)
    }

    val brand = stringResource(R.string.sugar_brand)
    val switchLabel = stringResource(R.string.sugar_mascot_switch)
    val currentColor = stringResource(palette.labelRes)
    val pose = if (reducedMotion) MascotPose() else motion.value
    Box(Modifier.size(size + 4.dp), contentAlignment = Alignment.Center) {
        SugarMascotVolume(
            palette = palette,
            yaw = pose.yaw,
            pitch = pose.pitch,
            modifier = Modifier.size(size).graphicsLayer {
                translationX = pose.x.dp.toPx()
                translationY = pose.y.dp.toPx()
            },
        )
        Box(Modifier.matchParentSize().clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = switchLabel) {
                val options = SugarMascotPalette.entries
                palette = options[(palette.ordinal + 1) % options.size]
                preferences.edit().putString(MascotPaletteKey, palette.name).apply()
            }
            .semantics { contentDescription = brand; stateDescription = currentColor })
    }
}

internal enum class MascotAction { Loading, Thinking, Replying, NeedsAction, Completed, Failed }

@Composable
internal fun SugarMascotAction(action: MascotAction) {
    val reduced = LocalReducedMotion.current
    val (palette, motion) = when (action) {
        MascotAction.Loading -> {
            MascotLoadingWave(reduced)
            return
        }
        MascotAction.Thinking -> SugarMascotPalette.OceanBlue to ThinkingMotion
        MascotAction.Replying -> SugarMascotPalette.LimeCyan to ReplyMotion
        MascotAction.NeedsAction -> SugarMascotPalette.HoneyAmber to ConfirmMotion
        MascotAction.Completed -> SugarMascotPalette.MintJade to SuccessMotion
        MascotAction.Failed -> SugarMascotPalette.CoralPeach to FailureMotion
    }
    val rest = if (action == MascotAction.NeedsAction) ConfirmationPose else MascotPose()
    val pose = remember { Animatable(MascotPose(), MascotPoseConverter) }
    LaunchedEffect(action, reduced) {
        if (reduced) return@LaunchedEffect
        val thinking = action == MascotAction.Thinking
        do {
            pose.snapTo(MascotPose())
            pose.animateTo(if (thinking) MascotPose(yaw = 360f) else rest, motion)
        } while (thinking || action == MascotAction.Replying)
    }
    val current = if (reduced) rest else pose.value
    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
        SugarMascotVolume(palette, current.yaw, current.pitch, Modifier.size(26.dp).graphicsLayer {
            translationX = current.x.dp.toPx()
            translationY = current.y.dp.toPx()
        })
    }
}

@Composable
private fun MascotLoadingWave(reduced: Boolean) {
    val phase = if (reduced) null else rememberInfiniteTransition(label = "mascot loading").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1450, easing = LinearEasing)), label = "wave",
    )
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(Modifier.height(28.dp), horizontalArrangement = Arrangement.spacedBy(1.dp),
        verticalAlignment = Alignment.CenterVertically) {
        repeat(5) { index ->
            val order = if (rtl) 4 - index else index
            SugarMascotVolume(SugarMascotPalette.OceanBlue, yaw = 0f, pitch = RestingPitch,
                modifier = Modifier.size(14.dp).graphicsLayer {
                    val progress = phase?.let { (it.value - order * .13f) / .40f } ?: 0f
                    translationY = if (progress in 0f..1f) -5.dp.toPx() * sin(progress * PI).toFloat() else 0f
                },
            )
        }
    }
}

private const val MascotPaletteKey = "palette"
private const val RestingPitch = 8f

private data class MascotPose(
    val yaw: Float = 0f,
    val pitch: Float = RestingPitch,
    val x: Float = 0f,
    val y: Float = 0f,
)

private val MascotPoseConverter = TwoWayConverter<MascotPose, AnimationVector4D>(
    convertToVector = { AnimationVector4D(it.yaw, it.pitch, it.x, it.y) },
    convertFromVector = { MascotPose(it.v1, it.v2, it.v3, it.v4) },
)

private val MascotSequence = keyframes<MascotPose> {
    durationMillis = 2060
    // Turn, jump and land, then sway left and right.
    MascotPose() at 0 using FastOutSlowInEasing
    MascotPose(yaw = 360f) at 1080 using LinearOutSlowInEasing
    MascotPose(yaw = 360f, pitch = -5f, y = -13f) at 1310 using FastOutLinearInEasing
    MascotPose(yaw = 360f) at 1510 using FastOutSlowInEasing
    MascotPose(yaw = 340f, pitch = 11f, x = -8f) at 1670 using FastOutSlowInEasing
    MascotPose(yaw = 378f, pitch = 6f, x = 8f) at 1850 using FastOutSlowInEasing
    MascotPose(yaw = 360f) at 2060
}

private val ThinkingMotion = keyframes<MascotPose> {
    durationMillis = 2050
    MascotPose() at 0 using FastOutSlowInEasing
    MascotPose(yaw = 360f) at 1330
    MascotPose(yaw = 360f) at 2050
}

private val ReplyMotion = keyframes<MascotPose> {
    durationMillis = 1360
    MascotPose() at 0 using LinearOutSlowInEasing
    MascotPose(pitch = -4f, y = -5f) at 430 using FastOutSlowInEasing
    MascotPose() at 940
    MascotPose() at 1360
}

private val ConfirmationPose = MascotPose(pitch = 30f, y = 1f)
private val ConfirmMotion = keyframes<MascotPose> {
    durationMillis = 410
    MascotPose() at 0 using FastOutSlowInEasing
    ConfirmationPose at 410
}

private val SuccessMotion = keyframes<MascotPose> {
    durationMillis = 650
    MascotPose(pitch = 3f, y = -6f) at 0 using FastOutLinearInEasing
    MascotPose(pitch = 17f, y = 4f) at 250 using LinearOutSlowInEasing
    MascotPose(pitch = 4f, y = -2.5f) at 415 using FastOutSlowInEasing
    MascotPose() at 650
}

private val FailureMotion = keyframes<MascotPose> {
    durationMillis = 650
    MascotPose() at 0 using LinearOutSlowInEasing
    MascotPose(pitch = -29f, x = 3f, y = -2f) at 130
    MascotPose(pitch = -29f, x = 3f, y = -2f) at 260 using FastOutSlowInEasing
    MascotPose() at 650
}

private val SugarMascotPalette.labelRes: Int
    get() = when (this) {
        SugarMascotPalette.LimeCyan -> R.string.sugar_mascot_lime_cyan
        SugarMascotPalette.Amethyst -> R.string.sugar_mascot_amethyst
        SugarMascotPalette.HoneyAmber -> R.string.sugar_mascot_honey_amber
        SugarMascotPalette.CoralPeach -> R.string.sugar_mascot_coral_peach
        SugarMascotPalette.MintJade -> R.string.sugar_mascot_mint_jade
        SugarMascotPalette.FrostSlate -> R.string.sugar_mascot_frost_slate
        SugarMascotPalette.Raspberry -> R.string.sugar_mascot_raspberry
        SugarMascotPalette.OceanBlue -> R.string.sugar_mascot_ocean_blue
    }
