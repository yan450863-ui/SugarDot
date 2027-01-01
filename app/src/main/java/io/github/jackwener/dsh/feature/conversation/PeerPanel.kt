package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.core.remote.RemoteKind
import io.github.jackwener.dsh.feature.settings.HostTrustCheck
import io.github.jackwener.dsh.feature.settings.RemoteViewModel
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.jackwener.dsh.core.remote.RemoteState
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.jackwener.dsh.core.remote.PeerCall
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.BtnVariant

@Composable
internal fun PhoneRequests(vm: HomeViewModel,id: String,running: Boolean) {
    val links by vm.peers.links.collectAsStateWithLifecycle()
    val link = links[id]?.takeIf { it.phoneTools } ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val states by vm.remoteStates.collectAsStateWithLifecycle()
    if (running || states[link.host.id] !is RemoteState.Connected) return
    var pending by remember(id,link) { mutableStateOf<Pair<PeerCall,CompletableDeferred<Boolean>>?>(null) }
    LaunchedEffect(id,link,lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                try {
                    val call = vm.peers.nextPhoneCall(id,link)
                    if (call != null) {
                        val result = vm.processPhoneCall(id,link,call) {
                            val answer = CompletableDeferred<Boolean>()
                            pending = call to answer
                            try { withTimeoutOrNull(45000) { answer.await() } == true }
                            finally { pending = null }
                        }
                        vm.peers.finishCall(id,link,call,result)
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { delay(3000) }
                delay(3000)
            }
        }
    }
    pending?.let { (call,answer) ->
        DDialog({ answer.complete(false) },"电脑请求操作手机",buttons = {
            DButton("跳过",{ answer.complete(false) },variant = BtnVariant.Outline)
            DButton("允许一次",{ answer.complete(true) })
        }) {
            Text(link.title)
            Text(call.label)
        }
    }
}

@Composable
internal fun PeerPanel(vm: HomeViewModel, id: String) {
    val hosts by vm.hosts.collectAsStateWithLifecycle()
    val links by vm.peers.links.collectAsStateWithLifecycle()
    val states by vm.remoteStates.collectAsStateWithLifecycle()
    val link = links[id]
    var open by remember(id) { mutableStateOf(false) }
    var status by remember(id) { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val available = hosts.filter { it.desktopBridge }
    val online = link != null && states[link.host.id] is RemoteState.Connected
    OutlinedButton(onClick = { open = true; status = "" }, modifier = Modifier.fillMaxWidth()) {
        Text(if (link == null) "跨设备协作" else link.title + if (online) " · 通道已连接" else " · 连接已断开")
    }
    if (!open) return
    val remote: RemoteViewModel = hiltViewModel()
    var selected by remember { mutableStateOf(available.firstOrNull()?.id) }
    val host = available.find { it.id == selected }
    var mcp by remember { mutableStateOf(true) }
    var agent by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = { if (!busy) open = false }, title = { Text("当前对话 · 跨设备协作") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (link != null) {
                Text(link.title)
                available.find { it.id == link.host.id }?.let { current ->
                    HostTrustCheck(current.coopTrusted, !busy) { remote.trust(current, it) }
                }
                Text(when {
                    link.phoneTools -> "本对话在前台且空闲时，可查询手机状态和应用版本、在辅助屏打开应用或滚动。操作遵循对话权限。"
                    link.mode == "mcp" -> "当前助手仅支持协作消息。"
                    else -> "任务使用单独的远程会话，不会切换工作区。"
                })
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            status = vm.peers.inspect(id, link)
                        } finally { busy = false }
                    }
                }) { Text("检查连接") }
                Text("断开不终止已受理的任务。")
            } else if (available.isEmpty()) Text("请在设置 → 远程主机扫码配对。仅协作配对不会切换工作区。")
            else {
                for (h in available) TextButton({ if (selected != h.id) { selected = h.id; pin = ""; status = "" }; if (h.coopOnly) mcp = true }, enabled = !busy) {
                    Column {
                        Text((if (selected == h.id) "✓ " else "") + h.displayName)
                        Text(h.endpoint, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (host != null) HostTrustCheck(host.coopTrusted, !busy) { remote.trust(host, it) }
                if (host?.coopOnly != true) io.github.jackwener.dsh.core.designsystem.Segmented(listOf("原生派工", "MCP 收件箱"), if (mcp) 1 else 0, { if (!busy) mcp = it == 1 })
                if (mcp) {
                    val invalid = agent.isNotEmpty() && !agent.matches(peerNamePattern)
                    OutlinedTextField(agent, { agent = it.trim(); status = "" }, enabled = !busy,
                        singleLine = true, label = { Text("助手显示的协作名称") },
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
                        isError = invalid)
                    if (invalid) Text("请填写 1–32 位英文字母、数字、下划线或短横线，不能含空格。",
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(pin, { pin = it.filter { c -> c in '0'..'9' }.take(8); status = "" },
                        enabled = !busy, singleLine = true, label = { Text("助手的 8 位一次码") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        visualTransformation = PasswordVisualTransformation())
                }
                Text(if (mcp) "仅绑定可信电脑。对话前台空闲时可查手机电量、存储和应用版本，按本对话权限在辅助屏打开应用、滚动页面。不会读取主屏。" else "在电脑新建专用会话，任务在电脑授权范围内执行。")
                if (host?.coopOnly != true) Text("在电脑连接助手的「高级设置」中选择这台手机，点「授权」开启协作。")
                Text("有效期最多 1 小时。发送和取消任务跟随当前对话权限，不自动同步聊天记录。")
            }
            if (status.isNotEmpty()) Text(status)
        }
    }, confirmButton = {
        if (link != null) TextButton({ scope.launch { vm.peers.close(id) }; open = false }, enabled = !busy) { Text("断开协作") }
        else if (host != null) TextButton(onClick = {
            busy = true; status = "正在连接…"
            val name = if (mcp) agent else if (host.displayKind == RemoteKind.DshNext) "DSH" else "Codex"
            scope.launch {
                try {
                    if (vm.peers.link(id, host, name, if (mcp) pin else "")) open = false
                    else status = "未绑定，请检查助手与插件版本、设备授权、协作名称及一次码。"
                } finally { pin = ""; busy = false }
            }
        }, enabled = !busy && (!mcp || pin.length == 8 && agent.matches(peerNamePattern))) { Text("绑定") }
    }, dismissButton = { TextButton({ open = false }, enabled = !busy) { Text("关闭") } })
}

private val peerNamePattern = Regex("[a-zA-Z0-9_-]{1,32}")
