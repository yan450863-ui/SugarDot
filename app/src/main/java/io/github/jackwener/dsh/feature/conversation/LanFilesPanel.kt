package io.github.jackwener.dsh.feature.conversation

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.remote.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import java.util.UUID
import io.github.jackwener.dsh.core.designsystem.Segmented

@Composable
internal fun LanFilesPanel(vm: HomeViewModel, id: String, preset: PermissionPreset, running: Boolean, pair: () -> Unit) {
    val hosts by vm.hosts.collectAsStateWithLifecycle()
    val links by vm.lanFiles.links.collectAsStateWithLifecycle()
    val computers = hosts.filter { it.filesOnly }
    val link = links[id]
    var open by remember { mutableStateOf(false) }
    PanelSummary(R.drawable.dsw_folder_open_outline, "局域网文件",
        link?.let { it.folder + " · " + it.host.host } ?: "在本机对话中查找、收发电脑文件",
        if (link?.tools != null) "电脑工具" else if (link != null) "已选择" else if (computers.isEmpty()) "配对" else "选择电脑", Color(0xff328c83)) {
        if (computers.isEmpty()) pair() else open = true
    }
    if (!open) return
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var page by remember { mutableStateOf<LanPage?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var picking by remember { mutableStateOf<LanFiles.Link?>(null) }
    var uploaded by remember(link) { mutableStateOf<List<String>>(emptyList()) }
    val writable = preset != PermissionPreset.ReadOnly
    var tasks by remember(link) { mutableStateOf(false) }
    var receipts by remember(link) { mutableStateOf<List<LanReceipt>?>(null) }
    var refresh by remember(link) { mutableIntStateOf(0) }
    var pollError by remember(link) { mutableStateOf("") }
    val tools = link?.tools
    LaunchedEffect(link,tasks,busy,refresh,running) {
        if (link == null || tools == null || !tasks || busy || running) return@LaunchedEffect
        pollError = ""
        try {
            do {
                val rows = vm.lanFiles.jobs(id,link,"status",buildJsonObject {}) { true }
                receipts = rows
                if (rows.none { it.ongoing }) break
                delay(3000)
            } while (true)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { pollError = (e as? LanFailure)?.message ?: "暂时无法核对，请稍后刷新。" }
    }
    fun runRequest(start: String, request: suspend () -> String) {
        if (busy) return
        busy = true
        message = start
        job = scope.launch {
            try { message = request() }
            catch (e: CancellationException) { message = "已取消，请核对接收目录。"; throw e }
            catch (e: LanFailure) { message = e.message.orEmpty() }
            catch (_: Exception) { message = "未能确认结果，请检查电脑共享状态和接收目录。" }
            finally { busy = false }
        }
    }
    LaunchedEffect(id) {
        val host = computers.singleOrNull() ?: return@LaunchedEffect
        if (link == null && !running) runRequest("正在连接电脑…") {
            vm.lanFiles.select(id, host)
            ""
        }
    }
    fun size(bytes: Long) = Formatter.formatShortFileSize(context,bytes)
    val progress = { done: Long, total: Long ->
        message = "传输中  " + size(done) + if (total > 0) " / " + size(total) else ""
    }
    fun fetch(path: String) {
        if (link == null || !writable) return
        runRequest("准备接收…") {
            "已保存到手机\n" + vm.lanFiles.fetch(id,link,path,{ vm.canTransfer(id) },progress)
        }
    }
    fun task(action: String, args: JsonObject) {
        if (link == null || (!writable && action != "status")) return
        tasks = true
        runRequest("正在核对电脑任务…") {
            val row = vm.lanFiles.jobs(id,link,action,args) { action == "status" || vm.canTransfer(id) }.single()
            receipts = listOf(row) + receipts.orEmpty().filterNot { it.request == row.request }
            row.reply ?: if (action == "start") "关闭面板后电脑会继续处理。" else row.label
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val original = picking
        picking = null
        if (uris.size > 24) { message = "一次最多选 24 个文件。"; return@rememberLauncherForActivityResult }
        if (uris.isNotEmpty() && original != null && original === link && writable) {
            uploaded = emptyList()
            runRequest("准备发送…") {
                for ((i,uri) in uris.withIndex()) {
                    val path = vm.lanFiles.send(id, original, uri, { vm.canTransfer(id) }) { done,total ->
                        progress(done,total)
                        if (uris.size > 1) message = (i+1).toString() + "/" + uris.size + " · " + message
                    }
                    uploaded = uploaded + path
                }
                "已传到电脑 · " + uploaded.size + " 个文件"
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) open = false },
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(link?.folder ?: "选择电脑", maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (tools != null) Segmented(listOf("文件","电脑任务"),if (tasks) 1 else 0,{
                    if (!busy) { tasks = it == 1; message = "" }
                }, compact = true)
            }
        },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 390.dp),verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (link == null) {
                    if (running) item { Text("请等这轮对话结束再切换电脑。") }
                    items(computers, key = { it.id }) { host ->
                        OutlinedButton(onClick = {
                            runRequest("正在核对共享文件夹…") {
                                vm.lanFiles.select(id,host)
                                "可以直接在对话里说「帮我在电脑上找文件」。"
                            }
                        }, enabled = !busy && !running, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(host.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(host.endpoint, style = DshType.xs13)
                            }
                        }
                    }
                    item { TextButton(onClick = pair, enabled = !busy) { Text("配对其他电脑") } }
                } else if (tools != null && tasks) {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(tools.available.joinToString(" · ") { recipeLabel(it) },style = DshType.xs13)
                                tools.model?.let { Text(it,style = DshType.xs13) }
                            }
                            TextButton({ refresh++ },enabled = !busy) { Text("刷新") }
                        }
                        if (pollError.isNotEmpty()) Text(pollError,style = DshType.s14)
                        else if (receipts?.isEmpty() == true) Text("本对话暂无电脑任务。可以在对话里直接说要处理哪个文件。",style = DshType.s14)
                        else if (running) Text("本轮对话结束后自动核对。",style = DshType.s14)
                        else if (receipts == null) Text("正在核对…",style = DshType.s14)
                    }
                } else {
                    item {
                        Text(link.host.host + if (writable) "  ·  单个文件最多 512 MB" else "  ·  当前对话只读",style = DshType.xs13)
                        OutlinedTextField(query, { query = it.take(120) }, singleLine = true, enabled = !busy,
                            placeholder = { Text("文件名或关键词") }, modifier = Modifier.fillMaxWidth())
                        Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = {
                                page = null
                                runRequest("查找中…") {
                                    val result = vm.lanFiles.find(id,link,query)
                                    page = result
                                    when {
                                        result.limited -> "仅显示部分结果，请缩小查找范围。"
                                        result.files.isEmpty() -> "未找到匹配的文件。"
                                        else -> "找到 " + result.files.size + " 个文件"
                                    }
                                }
                            },enabled = !busy) { Text("查找") }
                            if (writable) TextButton(onClick = {
                                picking = link
                                picker.launch(arrayOf("*/*"))
                            },enabled = !busy) { Text("发到电脑") }
                        }
                    }
                }
                if (message.isNotBlank()) item { Text(message,style = DshType.xs13) }
                if (!tasks && uploaded.isNotEmpty()) item {
                    Text("电脑收件箱 · " + uploaded.size + " 项已确认",style = DshType.s14)
                    Text(uploaded.joinToString("\n") { it.substringAfterLast('/') },style = DshType.xs13)
                    if (writable && !busy && tools != null) Row {
                        val images = uploaded.size <= 12 && uploaded.all { it.substringAfterLast('.').lowercase() in setOf("png","jpg","jpeg","webp") }
                        for (choice in listOfNotNull(if (images) "slideshow" else null,"zip").filter { it in tools.available }) {
                            TextButton({
                                task("start",buildJsonObject {
                                    put("request",UUID.randomUUID().toString().take(12))
                                    put("kind",choice); putJsonArray("paths") { uploaded.forEach { add(it) } }
                                })
                            }) { Text(if (choice == "slideshow") "按顺序做视频" else recipeLabel(choice)) }
                        }
                    }
                }
                if (link != null && tasks) items(receipts.orEmpty(), key = { it.request }) { row ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(recipeLabel(row.kind) + " · " + row.label,style = DshType.s14)
                            Text(row.request,style = DshType.xs13,maxLines = 1,overflow = TextOverflow.Ellipsis)
                            if (row.ongoing) LinearProgressIndicator(progress = { row.progress / 100f },modifier = Modifier.fillMaxWidth())
                            row.size?.let { Text(size(it),style = DshType.xs13) }
                        }
                        val query = buildJsonObject { put("request",row.request) }
                        when {
                            writable && row.state == "running" -> TextButton({ task("cancel",query) },enabled = !busy) { Text("取消任务") }
                            writable && row.file != null -> TextButton({ fetch(row.file) },enabled = !busy) { Text("取回") }
                            row.kind == "ask_model" && row.state == "done" -> TextButton({ task("status",query) },enabled = !busy) { Text("回复") }
                        }
                    }
                }
                if (link != null && !tasks) items(page?.files.orEmpty()) { item ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(item.path,style = DshType.s14, maxLines = 3, overflow = TextOverflow.MiddleEllipsis)
                            Text(size(item.size),style = DshType.xs13)
                        }
                        if (writable) TextButton({ fetch(item.path) },enabled = !busy && item.size <= LAN_LIMIT) { Text("取回") }
                    }
                    if (writable && tools != null && item.size <= LAN_LIMIT) {
                        val kind = when (item.path.substringAfterLast('.').lowercase()) {
                            "java" -> "java_jar"
                            "js" -> "check_js"
                            "mp4","mov","m4v","webm","mkv" -> "video"
                            else -> null
                        }
                        Row {
                            for (choice in listOfNotNull(kind,"zip").filter { it in tools.available }) {
                                TextButton(enabled = !busy, onClick = {
                                    task("start",buildJsonObject {
                                        put("request",UUID.randomUUID().toString().take(12))
                                        put("kind",choice); putJsonArray("paths") { add(item.path) }
                                    })
                                }) { Text(recipeLabel(choice)) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton({ if (busy) job?.cancel() else open = false }) { Text(if (busy) "取消" else "完成") } },
        dismissButton = {
            if (link != null) TextButton({
                vm.lanFiles.forget(id)
                page = null
                message = ""
            },enabled = !busy) { Text("断开") }
        },
    )
}
