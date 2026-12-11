package io.github.jackwener.dsh.localmodel

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

private val Background = Color(0xFFEEF1F7)
private val Accent = Color(0xFF60509B)
private val Muted = Color(0xFF616777)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(
                primary = Accent,
                background = Background,
                surface = Color.White,
                onSurface = Color(0xFF202333),
                onSurfaceVariant = Muted,
            )) {
                LocalScreen((application as LocalApp).runtime)
            }
        }
    }
}

@Composable
private fun LocalScreen(runtime: ModelRuntime) {
    val state by runtime.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(runtime::importModel)
    }
    val textPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(runtime::attach)
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        val preferences = context.getSharedPreferences("local-ui", 0)
        if (Build.VERSION.SDK_INT >= 33 && !preferences.getBoolean("notificationAsked", false)) {
            preferences.edit().putBoolean("notificationAsked", true).apply()
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
    var menu by remember { mutableStateOf(false) }
    var clearDialog by remember { mutableStateOf(false) }
    var licenseDialog by remember { mutableStateOf(false) }
    var diagnosticsText by remember { mutableStateOf<String?>(null) }
    Box(Modifier.fillMaxSize().background(Background)) {
        Image(painterResource(R.drawable.chat_background), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.55f)
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("SugarDot 本地", fontSize = 21.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                ActionIcon(R.drawable.ic_new, "新建对话", !state.busy && state.messages.isNotEmpty()) { clearDialog = true }
                Box {
                    ActionIcon(R.drawable.ic_more, "更多") { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("运行记录") }, onClick = { menu = false; diagnosticsText = runtime.diagnostics() })
                        DropdownMenuItem(text = { Text("开源许可") }, onClick = { menu = false; licenseDialog = true })
                    }
                }
            }
            ModelPanel(state, runtime, { modelPicker.launch(arrayOf("*/*")) })
            state.error?.let { error ->
                Surface(color = Color(0xFFFFEDEA), shape = RoundedCornerShape(16.dp), modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Row(Modifier.padding(start = 14.dp), verticalAlignment = Alignment.Top) {
                        SelectionContainer(Modifier.weight(1f).heightIn(max = 150.dp).verticalScroll(rememberScrollState()).padding(vertical = 12.dp)) {
                            Text(error, fontSize = 13.sp, color = Color(0xFF8D2922))
                        }
                        ActionIcon(R.drawable.ic_close, "关闭错误") { runtime.dismissError() }
                    }
                }
            }
            Conversation(state, Modifier.weight(1f))
            Surface(color = Color.White.copy(alpha = 0.94f), shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
                Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 8.dp)) {
                    state.attachment?.let { attachment ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Icon(painterResource(R.drawable.ic_attach), null, Modifier.padding(start = 12.dp).size(18.dp), tint = Accent)
                            Text(attachment.name, Modifier.weight(1f).padding(start = 8.dp), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            ActionIcon(R.drawable.ic_close, "移除附件", !state.busy) { runtime.removeAttachment() }
                        }
                    }
                    Row(verticalAlignment = Alignment.Bottom) {
                        ActionIcon(R.drawable.ic_attach, "添加文本附件", state.loaded && !state.busy) {
                            textPicker.launch(arrayOf("*/*"))
                        }
                        OutlinedTextField(
                            value = state.draft, onValueChange = runtime::draft,
                            label = { Text("消息") },
                            modifier = Modifier.weight(1f), shape = RoundedCornerShape(22.dp),
                            minLines = 1, maxLines = 5, enabled = !state.busy,
                        )
                        Spacer(Modifier.width(6.dp))
                        FilledIconButton(
                            onClick = { if (state.busy) runtime.stop() else runtime.send() },
                            enabled = state.busy || (state.loaded && (state.draft.isNotBlank() || state.attachment != null)),
                            modifier = Modifier.padding(bottom = 2.dp).size(48.dp),
                        ) {
                            Icon(painterResource(if (state.busy) R.drawable.ic_stop else R.drawable.ic_send), if (state.busy) "停止" else "发送", Modifier.size(22.dp))
                        }
                    }
                    state.promptTokens?.let { tokens ->
                        val speed = state.tokensPerSecond?.let { " · ${String.format(Locale.ROOT, "%.1f", it)} token/s" }.orEmpty()
                        Text("${String.format(Locale.ROOT, "%,d", tokens)} / 262,144 token$speed", color = Muted, fontSize = 11.sp, modifier = Modifier.padding(start = 54.dp, top = 5.dp))
                    }
                }
            }
        }
    }
    if (clearDialog) AlertDialog(
        onDismissRequest = { clearDialog = false }, title = { Text("新建对话？") },
        confirmButton = { TextButton(onClick = { clearDialog = false; runtime.newConversation() }) { Text("新建") } },
        dismissButton = { TextButton(onClick = { clearDialog = false }) { Text("取消") } },
    )
    if (licenseDialog) LicenseDialog { licenseDialog = false }
    diagnosticsText?.let { text ->
        AlertDialog(
            onDismissRequest = { diagnosticsText = null },
            title = { Text("运行记录") },
            text = {
                SelectionContainer(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text(text, fontSize = 12.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("SugarDot", text))
                    Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
                }) { Text("复制") }
            },
            dismissButton = { TextButton(onClick = { diagnosticsText = null }) { Text("关闭") } },
        )
    }
}

@Composable
private fun ModelPanel(state: LocalState, runtime: ModelRuntime, importModel: () -> Unit) {
    Surface(color = Color.White.copy(alpha = 0.9f), shape = RoundedCornerShape(20.dp), modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Qwen3.5-4B", fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    Text("262K · ${state.backend.label} · ${state.status}", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 5.dp))
                }
                if (state.busy) {
                    ActionIcon(R.drawable.ic_stop, "停止当前操作") { runtime.stop() }
                } else if (state.modelReady) {
                    Button(onClick = { if (state.loaded) runtime.unload() else runtime.load() }, enabled = state.historyReady) {
                        Text(if (state.loaded) "卸载内存" else "加载")
                    }
                }
            }
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InferenceBackend.entries.forEach { backend ->
                    TextButton(
                        onClick = { runtime.selectBackend(backend) },
                        enabled = state.historyReady && !state.busy && !state.loaded,
                        modifier = Modifier.background(
                            if (state.backend == backend) Color(0xFFE9E1FA) else Color.Transparent,
                            RoundedCornerShape(20.dp),
                        ),
                    ) { Text(backend.label) }
                }
            }
            if (!state.modelReady && !state.busy) {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = runtime::download, enabled = state.historyReady, modifier = Modifier.weight(1f)) { Text("下载 2.91 GB") }
                    TextButton(onClick = importModel, enabled = state.historyReady, modifier = Modifier.weight(1f)) { Text("导入 GGUF") }
                }
            }
            if (state.busy) {
                Spacer(Modifier.height(12.dp))
                if (state.work in listOf(Work.DOWNLOAD, Work.IMPORT, Work.VERIFY)) {
                    LinearProgressIndicator(progress = { (state.bytes.toFloat() / ModelSpec.BYTES).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun Conversation(state: LocalState, modifier: Modifier) {
    val list = rememberLazyListState()
    val last = state.messages.lastOrNull()
    var follow by remember { mutableStateOf(true) }
    // Only follow output while the user remains at the end of the conversation.
    LaunchedEffect(list) {
        snapshotFlow { list.canScrollForward to list.isScrollInProgress }.collect { (forward, scrolling) ->
            if (scrolling) follow = !forward
            else if (!forward) follow = true
        }
    }
    LaunchedEffect(state.messages.size, last?.text?.length) {
        if (follow && state.messages.isNotEmpty()) list.scrollToItem(state.messages.lastIndex, Int.MAX_VALUE)
    }
    if (state.messages.isEmpty()) {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Image(painterResource(R.drawable.ic_launcher_fg), null, Modifier.size(112.dp), alpha = 0.85f)
        }
        return
    }
    LazyColumn(state = list, modifier = modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        items(state.messages, key = { it.id }) { message ->
            val user = message.role == "user"
            Row(Modifier.fillMaxWidth(), horizontalArrangement = if (user) Arrangement.End else Arrangement.Start) {
                Surface(color = if (user) Color(0xFFE9E1FA) else Color.White.copy(alpha = 0.92f), shape = RoundedCornerShape(20.dp), modifier = Modifier.widthIn(max = 640.dp)) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        message.attachment?.let {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = if (message.text.isEmpty()) 0.dp else 8.dp)) {
                                Icon(painterResource(R.drawable.ic_attach), null, Modifier.size(17.dp), tint = Accent)
                                Text(it.name, fontSize = 12.sp, color = Accent, modifier = Modifier.padding(start = 6.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (message.text.isEmpty() && !user) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else if (message.text.isNotEmpty()) {
                            var expanded by remember(message.id) { mutableStateOf(false) }
                            val longText = user && message.text.length > 1200
                            SelectionContainer {
                                Text(if (longText && !expanded) message.text.take(1200) + "…" else message.text, fontSize = 16.sp, lineHeight = 25.sp)
                            }
                            if (longText) TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起" else "展开") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionIcon(icon: Int, label: String, enabled: Boolean = true, action: () -> Unit) {
    IconButton(onClick = action, enabled = enabled, modifier = Modifier.size(48.dp)) {
        Icon(painterResource(icon), label, Modifier.size(22.dp))
    }
}

@Composable
private fun LicenseDialog(close: () -> Unit) {
    val context = LocalContext.current
    var licenses by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        licenses = withContext(Dispatchers.IO) { context.assets.open("THIRD_PARTY_NOTICES.txt").bufferedReader().use { it.readText() } }
    }
    AlertDialog(onDismissRequest = close, title = { Text("开源许可") }, text = {
        SelectionContainer(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) { Text(licenses, fontSize = 12.sp) }
    }, confirmButton = { TextButton(onClick = close) { Text("关闭") } })
}
