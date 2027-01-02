package io.github.jackwener.dsh.service

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*

@Composable
private fun StatusMark(label: Int, modifier: Modifier = Modifier) {
    val working = label == R.string.float_think || label == R.string.float_reply ||
        label == R.string.float_execute || label == R.string.float_control
    val opacity = if (working) rememberInfiniteTransition(label = "working").animateFloat(
        1f, .52f, infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "pulse").value else 1f
    Box(modifier.alpha(opacity)) { SugarMark(22.dp) }
}

@Composable
private fun StatusDot(label: Int) {
    StateDot(when (label) {
        R.string.float_question, R.string.float_approval, R.string.float_access,
        R.string.float_takeover, R.string.sidebar_paused -> DotKind.Warn
        R.string.float_fail, R.string.float_error -> DotKind.Error
        R.string.float_done, R.string.float_idle -> DotKind.Done
        R.string.float_stop -> DotKind.Idle
        else -> DotKind.Info
    })
}

@Composable
private fun StatusLabel(label: Int, showDot: Boolean = true) {
    AnimatedContent(label, contentAlignment = Alignment.Center, label = "status") { value ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(value), Modifier.weight(1f, fill = false), color = Color.White,
                style = DshType.xxs12, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (showDot) StatusDot(value)
        }
    }
}

@Composable
internal fun FloatingPill(island: Boolean, label: Int, cameraHeight: Dp?) {
    if (!island) {
        Text(stringResource(label), Modifier.background(Color(0x880E1219), CircleShape).padding(horizontal = 10.dp, vertical = 5.dp),
            color = Color.White, style = DshType.xxs12, maxLines = 1)
        return
    }
    val atCamera = cameraHeight != null
    Box(Modifier.heightIn(min = 44.dp),
        contentAlignment = if (atCamera) Alignment.TopCenter else Alignment.Center) {
        val body = if (cameraHeight != null) Modifier.height(cameraHeight).padding(horizontal = 10.dp)
            else Modifier.animateContentSize().padding(horizontal = 12.dp, vertical = 6.dp)
        Row(Modifier.background(Color.Black, CircleShape).then(body),
            verticalAlignment = Alignment.CenterVertically) {
            val side = if (atCamera) Modifier.width(52.dp) else Modifier
            Row(side, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                StatusMark(label, if (atCamera) Modifier.offset(y = (-1.5).dp) else Modifier)
                if (atCamera) StatusDot(label)
            }
            Spacer(Modifier.width(if (atCamera) 36.dp else 12.dp))
            Box(side, contentAlignment = Alignment.Center) { StatusLabel(label, showDot = !atCamera) }
        }
    }
}
