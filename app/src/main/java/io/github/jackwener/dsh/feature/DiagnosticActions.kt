package io.github.jackwener.dsh.feature

import android.content.Intent
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.diagnostics.DiagnosticsExport
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.copyText
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DiagnosticActions(report: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val feedback = rememberFeedback()
    var exporting by remember { mutableStateOf(false) }
    var result by rememberSaveable(report) { mutableStateOf<String?>(null) }
    Text(stringResource(R.string.diag_note), style = DshType.xxs12, color = Dsh.colors.labelSecondary)
    result?.let { Text(it, style = DshType.xs13, color = Dsh.colors.labelPrimary) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        DButton(stringResource(if (exporting) R.string.diag_generating else R.string.diag_export), {
            exporting = true
            result = null
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    runCatching { DiagnosticsExport.export(context, report) }
                }
                exporting = false
                val message = saved.fold(
                    { context.getString(R.string.diag_exported, it) },
                    { context.getString(R.string.diag_export_failed, context.getString(R.string.diag_download_error)) }
                )
                result = message
                feedback.show(message, error = saved.isFailure)
            }
        }, variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !exporting)
        DButton(stringResource(R.string.share), {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
            runCatching { context.startActivity(Intent.createChooser(send, null)) }.onFailure { feedback.show("没有可用的分享应用", error = true) }
        }, variant = BtnVariant.Outline, size = BtnSize.Sm)
        DButton(stringResource(R.string.copy), { copyText(context, report) }, size = BtnSize.Sm)
    }
}
