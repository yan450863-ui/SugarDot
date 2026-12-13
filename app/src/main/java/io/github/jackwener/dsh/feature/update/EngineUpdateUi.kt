package io.github.jackwener.dsh.feature.update

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.update.*

@Composable
fun EngineUpdateSection(updater: EngineUpdater) {
    val state by updater.state.collectAsStateWithLifecycle()
    val version by updater.currentVersion.collectAsStateWithLifecycle()
    var showChanges by remember { mutableStateOf(false) }
    val statusId = when (state.phase) {
        EngineUpdatePhase.Idle -> R.string.upd_never
        EngineUpdatePhase.Checking -> R.string.upd_checking
        EngineUpdatePhase.UpToDate -> R.string.engine_update_none
        EngineUpdatePhase.Available -> R.string.engine_update_found
        EngineUpdatePhase.Downloading -> R.string.engine_update_downloading
        EngineUpdatePhase.Verifying -> R.string.upd_verifying
        EngineUpdatePhase.Waiting -> R.string.engine_update_waiting
        EngineUpdatePhase.Applying -> R.string.engine_update_applying
        EngineUpdatePhase.Installed -> R.string.engine_update_installed
        EngineUpdatePhase.Incompatible -> R.string.engine_update_incompatible
        EngineUpdatePhase.Failed -> when (state.error) {
            EngineUpdateError.Network -> R.string.engine_update_network
            EngineUpdateError.Dns -> R.string.network_diagnosis_error_dns
            EngineUpdateError.Connect -> R.string.network_diagnosis_error_connect
            EngineUpdateError.Tls -> R.string.network_diagnosis_error_tls
            EngineUpdateError.Timeout -> R.string.network_diagnosis_error_timeout
            is EngineUpdateError.Http -> R.string.engine_update_http
            EngineUpdateError.Space -> R.string.engine_update_space
            EngineUpdateError.Start -> R.string.engine_update_start_failed
            EngineUpdateError.Package, null -> R.string.engine_update_invalid
        }
    }
    val httpError = state.error as? EngineUpdateError.Http
    val status = if (httpError != null) stringResource(statusId, httpError.code) else stringResource(statusId)
    SettingsCard {
        SettingsRow(stringResource(R.string.engine_update_current), version, divider = false)
        SettingsRow(stringResource(R.string.engine_update_title), status, trailing = {
            when (state.phase) {
                EngineUpdatePhase.Checking, EngineUpdatePhase.Verifying, EngineUpdatePhase.Applying -> Spinner()
                EngineUpdatePhase.Downloading -> DButton(stringResource(R.string.upd_cancel), updater::cancelDownload,
                    variant = BtnVariant.Outline, size = BtnSize.Sm)
                EngineUpdatePhase.Waiting -> Unit
                EngineUpdatePhase.Available -> DButton(stringResource(R.string.upd_view), { showChanges = true }, size = BtnSize.Sm)
                EngineUpdatePhase.Failed -> DButton(stringResource(R.string.retry), updater::retry, size = BtnSize.Sm)
                else -> DButton(stringResource(R.string.upd_check), updater::checkNow, variant = BtnVariant.Outline, size = BtnSize.Sm)
            }
        })
        if (state.phase == EngineUpdatePhase.Downloading) {
            val context = LocalContext.current
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LinearProgressIndicator(progress = { (state.done.toFloat() / state.total.coerceAtLeast(1)).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.upd_progress, Formatter.formatShortFileSize(context, state.done),
                    Formatter.formatShortFileSize(context, state.total)), style = DshType.xxs12, color = Dsh.colors.labelSecondary)
            }
        }
    }
    if (showChanges && state.phase == EngineUpdatePhase.Available) {
        DDialog({ showChanges = false }, stringResource(R.string.engine_update_title), buttons = {
            DButton(stringResource(R.string.upd_later), { showChanges = false }, variant = BtnVariant.Outline, size = BtnSize.Sm)
            DButton(stringResource(R.string.upd_update), { showChanges = false; updater.download() }, size = BtnSize.Sm)
        }) {
            val notes = state.notes[LocalConfiguration.current.locales[0].language]
                ?: state.notes["en"] ?: state.notes.values.firstOrNull().orEmpty()
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                if (notes.isBlank()) Text(stringResource(R.string.upd_no_notes), style = DshType.s14) else DshMarkdown(notes)
            }
        }
    }
}
