package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.feature.DiagnosticActions

/**
 * 复制诊断信息: the whole report is shown first; only 复制 / 分享 / 导出到文件 take it anywhere (share
 * goes through the system chooser; the export adds the redacted engine log tail, [DiagnosticActions]).
 * Nothing is sent automatically.
 */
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
    SettingsWindow(onDismiss, stringResource(R.string.diag_title)) {
        val feedback = rememberFeedback()
        androidx.compose.runtime.LaunchedEffect(failed) {
            if (failed) feedback.show(context.getString(R.string.diag_generation_error), error = true)
        }
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val text = report
            if (text == null) {
                Text(stringResource(if (failed) R.string.diag_generation_error else R.string.diag_generating),
                    style = DshType.s14, color = if (failed) c.error else c.labelSecondary)
                if (failed) DButton(stringResource(R.string.retry), { failed = false })
                return@Column
            }
            SelectionContainer(Modifier.weight(1f, fill = false).fillMaxWidth().clip(Radius.lg).background(c.codeBlock)) {
                Text(text, Modifier.verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(12.dp),
                    style = DshType.mono11, color = c.labelPrimary)
            }
            DiagnosticActions(text)
        }
    }
}
