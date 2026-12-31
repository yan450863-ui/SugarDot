package io.github.jackwener.dsh.feature.settings

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BoundedBottomSheet
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.copyText
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.diagnostics.DiagnosticsExport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 复制诊断信息: the whole report is shown first; only 复制 / 分享 / 导出到文件 take it anywhere (share
 * goes through the system chooser; the export adds the redacted engine log tail, [DiagnosticsExport]).
 * Nothing is sent automatically.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsSheet(generate: suspend () -> String, onDismiss: () -> Unit) {
    var report by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(failed) {
        if (!failed) try {
            report = generate()
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
        }
    }
    val c = Dsh.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exporting by remember { mutableStateOf(false) }
    var exported by remember { mutableStateOf<Result<String>?>(null) }
    BoundedBottomSheet(onDismiss, containerColor = c.bgLayer2,
        shape = Radius.panel.copy(bottomStart = androidx.compose.foundation.shape.CornerSize(0.dp), bottomEnd = androidx.compose.foundation.shape.CornerSize(0.dp)),
        scrimColor = c.scrim) {
        val feedback = rememberFeedback()
        androidx.compose.runtime.LaunchedEffect(failed) {
            if (failed) feedback.show(context.getString(R.string.diag_generation_error), error = true)
        }
        Column(Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.85f).dp)
            .navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.diag_title), style = DshType.l20, color = c.labelPrimary)
            val text = report
            if (text == null) {
                Text(stringResource(if (failed) R.string.diag_generation_error else R.string.diag_generating),
                    style = DshType.s14, color = if (failed) c.error else c.labelSecondary)
                if (failed) DButton(stringResource(R.string.retry), { failed = false })
                return@Column
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.diag_note), style = DshType.xs13, color = c.labelSecondary)
                SelectionContainer(Modifier.fillMaxWidth().clip(Radius.lg).background(c.codeBlock)) {
                    Text(text, Modifier.horizontalScroll(rememberScrollState()).padding(12.dp),
                        style = DshType.mono11, color = c.labelPrimary)
                }
            }
            if (exporting) Spinner(color = c.actionInk)
            exported?.let { result ->
                val error = result.exceptionOrNull()
                SelectionContainer {
                    Text(if (error == null) stringResource(R.string.diag_exported, result.getOrThrow())
                        else stringResource(R.string.diag_export_failed, error.message ?: error.javaClass.simpleName),
                        Modifier.heightIn(max = 96.dp).verticalScroll(rememberScrollState())
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        style = DshType.xs13, color = if (error == null) c.positiveInk else c.error)
                }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DButton(stringResource(R.string.diag_export), {
                    exported = null
                    exporting = true
                    scope.launch {
                        exported = withContext(Dispatchers.IO) {
                            runCatching { DiagnosticsExport.export(context, text) }
                        }
                        exporting = false
                        val failure = exported?.isFailure == true
                        feedback.show(context.getString(if (failure) R.string.module_failed else R.string.saved), error = failure)
                    }
                }, variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !exporting)
                DButton(stringResource(R.string.share), {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    runCatching { context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        .onFailure { feedback.show(context.getString(R.string.module_failed), error = true) }
                }, variant = BtnVariant.Outline, size = BtnSize.Sm)
                DButton(stringResource(R.string.copy), {
                    runCatching { copyText(context, text) }
                        .onFailure { feedback.show(context.getString(R.string.turn_copy_failed), error = true) }
                }, size = BtnSize.Sm)
            }
        }
    }
}
