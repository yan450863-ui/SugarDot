package io.github.jackwener.dsh.feature.sessiondetails

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.LoggedEvent
import io.github.jackwener.dsh.feature.conversation.HomeViewModel
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal fun diagnosticEvents(events: List<LoggedEvent>): JsonArray {
    val starts = mutableMapOf<Pair<String,String>, Long>()
    return buildJsonArray {
        for (event in events.sortedBy { it.time }) {
            val d = event.data
            fun field(k: String) = (d[k] as? JsonPrimitive)?.contentOrNull
            val step = field("turn") to field("step")
            val key = when (event.type) {
                "step/start", "assistant/message" -> "模型首字" to step.toString()
                "tool/call" -> "工具" to field("callId").orEmpty()
                "tool/result" -> "工具" to ((d["message"] as? JsonObject)?.get("toolCallId") as? JsonPrimitive)?.content.orEmpty()
                "llm/retry", "llm/retry-started" -> "网络重试等待" to field("retryId").orEmpty()
                else -> "授权等待" to ""
            }
            val duration = when (event.type) {
                "step/start", "tool/call", "llm/retry" -> { starts[key] = event.time; null }
                "assistant/message" -> starts.remove(key)?.let { begin -> field("firstTokenTime")?.toLongOrNull()?.minus(begin) }
                "tool/result", "llm/retry-started" -> starts.remove(key)?.let { event.time - it }
                "app/authorization-wait" -> field("durationMs")?.toLongOrNull()
                else -> null
            }
            addJsonObject {
                put("seq", event.seq); put("type", event.type); put("time", event.time)
                if (duration != null && duration >= 0) { put("metric", key.first); put("durationMs", duration) }
            }
        }
    }
}

@Composable
internal fun DeveloperTab(vm: HomeViewModel, id: String, events: List<LoggedEvent>, local: Boolean, running: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var diff by remember(id) { mutableStateOf("") }
    var feedback by remember(id) { mutableStateOf("") }
    var busy by remember(id) { mutableStateOf(false) }
    val report = remember(events) { diagnosticEvents(events) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) {
                requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(report.toString()) }
            } }.onSuccess { feedback = "事件已导出" }.onFailure { feedback = it.localizedMessage.orEmpty() }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DButton("导出诊断事件", { export.launch("session-events-${id.take(8)}.json") })
        val metrics = report.map { it.jsonObject }.filter { "durationMs" in it }
        for (label in listOf("模型首字", "工具", "授权等待", "网络重试等待")) {
            val last = metrics.lastOrNull { it["metric"]?.jsonPrimitive?.content == label }
            Text("$label · " + (last?.get("durationMs")?.let { "$it ms" } ?: "暂无记录"))
        }
        if (local) {
            DButton("查看 Git 差异", {
                busy = true; diff = ""; feedback = ""
                scope.launch { try {
                    val result = vm.gitDiff(id)
                    diff = listOf("staged" to "已暂存", "working" to "未暂存", "untracked" to "未跟踪文件").mapNotNull { (key, label) ->
                        result[key]?.jsonPrimitive?.content?.takeIf(String::isNotBlank)?.let { "$label\n$it" }
                    }.joinToString("\n")
                    if (diff.isEmpty()) feedback = "工作区无差异"
                } catch (c: CancellationException) { throw c } catch (e: Exception) { feedback = e.localizedMessage.orEmpty() } finally { busy = false } }
            }, enabled = !busy)
            DButton("审查当前改动", {
                if (vm.id == id) { vm.closeDetails(); vm.send("请只读审查当前项目的 Git 差异。区分已暂存、未暂存和未跟踪文件，优先报告有证据的行为回归，给出文件位置、影响和未验证项。不要修改文件。") }
            }, enabled = !running && !busy)
        }
        if (feedback.isNotEmpty()) Text(feedback)
        if (diff.isNotEmpty()) SelectionContainer { Text(diff, style = DshType.mono11) }
    }
}
