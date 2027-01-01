package io.github.jackwener.dsh.feature.conversation

import android.content.SharedPreferences
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialogFrame
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.update.AppUpdater
import io.github.jackwener.dsh.core.platform.Browser
import io.github.jackwener.dsh.core.update.EngineUpdateManifest
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.feature.startup.LocalStartupMascotHandoff
import java.time.LocalDate
import kotlinx.coroutines.delay

internal fun SharedPreferences.starInviteDue(today: LocalDate): Boolean {
    if (getBoolean("shown", false)) return false
    val days = getStringSet("days", emptySet()).orEmpty()
    if (days.size >= 3) return true
    val updated = days + today.toString()
    if (updated != days) edit().putStringSet("days", updated).apply()
    return updated.size >= 3
}

@Composable
internal fun GitHubStarPrompt(updater: AppUpdater, idle: Boolean) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("github-star", 0) }
    var due by remember { mutableStateOf(false) }
    LifecycleResumeEffect(prefs) {
        due = prefs.starInviteDue(LocalDate.now())
        onPauseOrDispose { due = false }
    }
    if (!due || !idle || LocalStartupMascotHandoff.current != null ||
        WindowInsets.ime.getBottom(LocalDensity.current) > 0) return
    val updating by updater.prompt.collectAsState()
    val localUpdate by updater.localPrompt.collectAsState()
    val checking by updater.checking.collectAsState()
    if (updating || localUpdate || checking) return

    var visible by remember { mutableStateOf(false) }
    if (!visible && !LocalWindowInfo.current.isWindowFocused) return
    LaunchedEffect(Unit) {
        delay(1000)
        if (!updater.agentBusy() && !prefs.getBoolean("shown", false)) {
            prefs.edit().remove("days").putBoolean("shown", true).apply()
            visible = true
        }
    }
    if (visible) StarInviteDialog { due = false }
}

@Composable
internal fun StarInviteDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val feedback = rememberFeedback()
    val error = stringResource(R.string.optimization_open_error)
    val colors = Dsh.colors
    DDialogFrame(onDismiss, maxWidth = 284.dp) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally) {
            InvitationSky()
            Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.star_invite_title), style = DshType.l20,
                    color = colors.labelPrimary, textAlign = TextAlign.Center)
                Text(stringResource(R.string.star_invite_body), Modifier.padding(top = 6.dp, bottom = 16.dp),
                    style = DshType.s14, color = colors.labelSecondary, textAlign = TextAlign.Center)
                DButton(stringResource(R.string.star_invite_open), {
                    if (Browser.openExternal(context, EngineUpdateManifest.REPO, browserOnly = true)) onDismiss()
                    else feedback.show(error, error = true)
                },
                    Modifier.fillMaxWidth(), size = BtnSize.Lg)
                DButton(stringResource(R.string.star_invite_skip), onDismiss,
                    Modifier.fillMaxWidth().padding(top = 2.dp), variant = BtnVariant.Ghost)
            }
        }
    }
}

@Composable
private fun InvitationSky() {
    val base = Dsh.colors.bgLayer2
    val star = remember {
        PathParser().parsePathString("M-9 -39 Q0 -57 9 -39 L18 -21 Q20 -17 25 -16 L43 -13 Q61 -10 48 4 L34 18 Q31 21 32 26 L35 45 Q38 61 22 53 L5 44 Q0 41 -5 44 L-22 53 Q-38 61 -35 45 L-32 26 Q-31 21 -34 18 L-48 4 Q-61 -10 -43 -13 L-25 -16 Q-20 -17 -18 -21 Z").toPath()
    }
    val glint = remember {
        PathParser().parsePathString("M0 -11 Q1 -1 9 0 Q1 1 0 11 Q-1 1 -9 0 Q-1 -1 0 -11").toPath()
    }
    Canvas(Modifier.fillMaxWidth().height(136.dp)) {
        val blue = Color(0xFF4D65D9)
        drawRect(Brush.verticalGradient(0f to blue, .52f to Color(0xFFABBAFF), 1f to base))
        fun glow(x: Float, tint: Color) {
            drawRect(Brush.radialGradient(listOf(tint, tint.copy(alpha = 0f)),
                Offset(size.width * x, size.height * .25f), size.height * .75f))
        }
        glow(.06f, Color(0xAA6CEBFF))
        glow(.92f, Color(0xCCB090FF))
        glow(.5f, Color(0xABFFF4DB))
        translate(center.x, center.y) {
            scale(size.height / 166f, pivot = Offset.Zero) {
                val random = kotlin.random.Random(42)
                repeat(64) {
                    drawCircle(Color.White, .4f + random.nextFloat(), Offset(random.nextFloat() * 400 - 200,
                        random.nextFloat() * 132 - 83), alpha = .3f + random.nextFloat() * .7f)
                }
                rotate(-15f, pivot = Offset.Zero) {
                    drawOval(Color.White, Offset(-130f, -33f), Size(260f, 66f), alpha = .62f, style = Stroke(.9f))
                    drawCircle(Color.White, 2.7f, Offset(110f, -17.6f))
                }
                fun shine(x: Float, y: Float, factor: Float) {
                    translate(x, y) { scale(factor, pivot = Offset.Zero) { drawPath(glint, Color.White) } }
                }
                shine(-85f, -24f, 1.05f)
                shine(72f, 20f, .86f)
                shine(51f, -50f, .55f)
                shine(-57f, 41f, .5f)
                rotate(10f, pivot = Offset.Zero) {
                    translate(0f, -7f) {
                        translate(1f, 5f) {
                            drawPath(star, Brush.horizontalGradient(listOf(Color(0xFFFFB531),
                                Color(0xFFF37B20), Color(0xFFFFBE39)), -50f, 50f))
                        }
                        drawPath(star, Brush.linearGradient(listOf(Color(0xFFFFF9BE), Color(0xFFFFDE50),
                            Color(0xFFFFAD1B)), Offset(-20f, -40f), Offset(15f, 48f)))
                        drawPath(star, Brush.verticalGradient(listOf(Color.White, Color(0xFFFFDF70)),
                            -38f, 38f), style = Stroke(1.6f))
                        drawLine(Color.White, Offset(-31f, -10f), Offset(-42f, -8f), strokeWidth = 3.2f, cap = StrokeCap.Round)
                        drawLine(Color.White, Offset(-12f, -22f), Offset(-4f, -37f), strokeWidth = 3.2f, cap = StrokeCap.Round)
                    }
                }
            }
        }
    }
}
