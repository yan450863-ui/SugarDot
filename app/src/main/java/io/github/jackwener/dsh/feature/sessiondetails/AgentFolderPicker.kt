package io.github.jackwener.dsh.feature.sessiondetails

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import androidx.compose.runtime.LaunchedEffect
import io.github.jackwener.dsh.core.designsystem.LocalSugarSettings
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.workspace.AgentExport
import io.github.jackwener.dsh.core.workspace.AgentExportDestination
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
internal class AgentExportModel @Inject constructor(val export: AgentExport) : ViewModel() {
    suspend fun grant(uri: Uri, flags: Int, create: Boolean): AgentExportDestination =
        if (create) export.createAgentUnder(uri, flags) else withContext(Dispatchers.IO) { export.grant(uri, flags) }
}

@Composable
internal fun rememberAgentFolderPicker(onSelected: (Uri, Int, Boolean) -> Unit, onError: (String) -> Unit): (Boolean) -> Unit {
    val unavailable = stringResource(R.string.agent_export_picker_unavailable)
    var create by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val intent = result.data
        val uri = intent?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) onSelected(uri, intent.flags, create)
    }
    return { createAgent ->
        create = createAgent
        try {
            launcher.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(
                    "com.android.externalstorage.documents", if (createAgent) "primary:Documents" else "primary:",
                ))
            })
        } catch (_: ActivityNotFoundException) {
            onError(unavailable)
        }
    }
}

@Composable
internal fun AgentFolderDialog(current: String?, error: String?, busy: Boolean, onPick: (Boolean) -> Unit, onDismiss: () -> Unit) {
    val dismiss = { if (!busy) onDismiss() }
    DDialog(dismiss, stringResource(R.string.agent_export_folder), buttons = {
        DButton(stringResource(R.string.sd_close), dismiss, variant = BtnVariant.Outline, enabled = !busy)
        DButton(stringResource(R.string.agent_export_picker), { onPick(false) }, enabled = !busy)
    }) {
        if (error != null && LocalSugarSettings.current) {
            val feedback = rememberFeedback()
            val message = stringResource(R.string.settings_folder_failed)
            LaunchedEffect(error) { feedback.show(message, error = true) }
        }
        current?.let { Text(stringResource(R.string.agent_export_current_folder, it), style = DshType.s14) }
        Text(stringResource(R.string.agent_export_folder_hint), style = DshType.s14)
        DButton(stringResource(R.string.agent_export_create), { onPick(true) }, Modifier.fillMaxWidth(), variant = BtnVariant.Outline, enabled = !busy)
        error?.let { Text(it, style = DshType.xs13, color = Dsh.colors.error) }
    }
}

@Composable
internal fun rememberConfigureAgentFolder(onChanged: () -> Unit = {}): () -> Unit {
    val model: AgentExportModel = hiltViewModel()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val feedback = if (LocalSugarSettings.current) rememberFeedback() else null
    var visible by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val pick = rememberAgentFolderPicker(onSelected = { uri, flags, create ->
        busy = true
        error = null
        scope.launch {
            try {
                val destination = model.grant(uri, flags, create)
                onChanged()
                visible = false
                val message = context.getString(R.string.agent_export_authorized, destination.label)
                if (feedback != null) feedback.show(message)
                else android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.localizedMessage ?: context.getString(R.string.agent_export_failed)
            } finally {
                busy = false
            }
        }
    }, onError = { error = it })
    if (visible) AgentFolderDialog(model.export.destinationLabel(), error, busy, pick, onDismiss = { visible = false; error = null })
    return { visible = true }
}

@Composable
internal fun AgentExportPermissionRows() {
    val model: AgentExportModel = hiltViewModel()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val feedback = rememberFeedback()
    var current by remember { mutableStateOf(model.export.destinationLabel()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val refresh = { current = model.export.destinationLabel() }
    LifecycleResumeEffect(model) { refresh(); onPauseOrDispose { } }
    val configure = rememberConfigureAgentFolder { refresh(); error = null }
    SettingsRow(stringResource(R.string.agent_export_folder), current ?: stringResource(R.string.agent_export_not_authorized),
        divider = current != null, onClick = { if (!busy) configure() })
    if (current != null) SettingsRow(stringResource(R.string.agent_export_revoke), divider = false, onClick = {
        if (!busy) {
            busy = true
            error = null
            scope.launch {
                try {
                    model.export.revokeDestination()
                    feedback.show(context.getString(R.string.settings_folder_revoked))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    val message = context.getString(R.string.settings_folder_failed)
                    error = failure.localizedMessage ?: message
                    feedback.show(message, error = true)
                } finally {
                    refresh()
                    busy = false
                }
            }
        }
    })
    error?.let { Text(it, style = DshType.xs13, color = Dsh.colors.error) }
}
