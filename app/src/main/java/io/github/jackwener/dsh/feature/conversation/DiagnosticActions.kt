package io.github.jackwener.dsh.feature.conversation

import android.content.Intent
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DiagnosticActions(report: String, onCopy: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val feedback = rememberFeedback()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) scope.launch {
            val success = withContext(Dispatchers.IO) {
                runCatching { requireNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(report.toByteArray()) } }.isSuccess
            }
            feedback.show(if (success) "报告已导出" else "报告未能写入，请检查目标位置", error = !success)
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onCopy) { Text("复制报告") }
        TextButton({ runCatching { save.launch("SugarDot-report.txt") }.onFailure { feedback.show("无法打开文件选择器", error = true) } }) { Text("导出") }
        TextButton({
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
            runCatching { context.startActivity(Intent.createChooser(send, "分享脱敏报告")) }.onFailure { feedback.show("没有可用的分享应用", error = true) }
        }) { Text("分享反馈") }
    }
}
