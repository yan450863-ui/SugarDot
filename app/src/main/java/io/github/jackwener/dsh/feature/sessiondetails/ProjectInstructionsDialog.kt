package io.github.jackwener.dsh.feature.sessiondetails

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.workspace.ProjectEntry
import io.github.jackwener.dsh.core.workspace.WorkspaceRepository
import io.github.jackwener.dsh.core.workspace.WorkspaceText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ProjectInstructionsDialog(project: ProjectEntry, repository: WorkspaceRepository, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var source by remember(project.id) { mutableStateOf<WorkspaceText?>(null) }
    var text by remember(project.id) { mutableStateOf("") }
    var error by remember(project.id) { mutableStateOf<String?>(null) }
    var saving by remember(project.id) { mutableStateOf(false) }
    var reload by remember(project.id) { mutableIntStateOf(0) }
    LaunchedEffect(project.id, reload) {
        try {
            val rule = repository.readProjectRule(project.id)
            source = rule
            text = rule.text
            error = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.localizedMessage ?: failure.javaClass.simpleName
        }
    }
    DDialog({ if (!saving) onDismiss() }, stringResource(R.string.project_rule_title), buttons = {
        DButton(stringResource(R.string.sd_cancel), onDismiss, enabled = !saving, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.sd_save), {
            val baseline = source ?: return@DButton
            val pending = text
            saving = true
            error = null
            scope.launch {
                try {
                    repository.saveProjectRule(project.id, pending, baseline.revision)
                    onDismiss()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error = failure.localizedMessage ?: failure.javaClass.simpleName
                } finally {
                    saving = false
                }
            }
        }, enabled = !saving && source?.let { !it.truncated && it.text != text } == true)
    }) {
        Text(project.name, style = DshType.s14m)
        Text("${project.path.trimEnd('/')}/AGENTS.md", style = DshType.mono11)
        Text(stringResource(R.string.project_rule_scope), style = DshType.xs13)
        when {
            source?.truncated == true -> Text(stringResource(R.string.sd_rule_too_large), style = DshType.xs13)
            source != null -> DInput(text, { if (!saving) text = it }, singleLine = false, minHeight = 144.dp)
        }
        error?.let {
            Text(it, style = DshType.xs13, color = Dsh.colors.error)
            if (source == null) StoragePermissionButton(onGranted = { reload++ })
        }
    }
}
