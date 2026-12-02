package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.LocalReducedMotion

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
