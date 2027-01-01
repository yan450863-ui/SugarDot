package io.github.jackwener.dsh.feature.conversation

import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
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
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.update.AppUpdater
import io.github.jackwener.dsh.feature.settings.projectLink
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
    val openProject = projectLink()
    DDialog(onDismiss, stringResource(R.string.star_invite_title), buttons = {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DButton(stringResource(R.string.star_invite_skip), onDismiss, variant = BtnVariant.Ghost)
            DButton(stringResource(R.string.star_invite_open), { onDismiss(); openProject() })
        }
    }) {
        Text(stringResource(R.string.star_invite_body), style = DshType.s14)
    }
}
