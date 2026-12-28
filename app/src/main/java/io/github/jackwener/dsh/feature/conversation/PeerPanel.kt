package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.core.remote.RemoteKind
import io.github.jackwener.dsh.core.remote.RemoteState
import kotlinx.coroutines.launch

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
                Text(if (link.mode == "mcp") "仅交换协作消息，第三方需主动读取。" else "任务使用单独的远程会话，不会切换工作区。")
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
                for (h in available) TextButton({ selected = h.id; if (h.coopOnly) mcp = true }, enabled = !busy) { Text((if (selected == h.id) "✓ " else "") + h.displayName) }
                if (host?.coopOnly != true) io.github.jackwener.dsh.core.designsystem.Segmented(listOf("原生派工", "MCP 收件箱"), if (mcp) 1 else 0, { if (!busy) mcp = it == 1 })
                if (mcp) {
                    OutlinedTextField(agent, { agent = it.take(32) }, enabled = !busy, singleLine = true, label = { Text("助手显示的协作名称") })
                    OutlinedTextField(pin, { pin = it.filter { c -> c in '0'..'9' }.take(8) }, enabled = !busy, singleLine = true, label = { Text("助手的 8 位一次码") })
                }
                Text(if (mcp) "仅共享本次协作收件箱，不开放手机操作。" else "在电脑新建专用会话，任务在电脑授权范围内执行。")
                if (host?.coopOnly != true) Text("电脑配对窗口需为本设备开启「允许协作」。")
                Text("有效期最多 1 小时。发送前逐次确认，不自动同步聊天记录。")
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
        }, enabled = !busy && (!mcp || pin.length == 8 && agent.matches(Regex("[a-zA-Z0-9_-]{1,32}")))) { Text("绑定") }
    }, dismissButton = { TextButton({ open = false }, enabled = !busy) { Text("关闭") } })
}
