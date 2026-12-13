package io.github.jackwener.dsh.feature.conversation

import android.media.MediaPlayer
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.workspace.WorkspaceFiles
import kotlinx.coroutines.*

internal class AudioWorkspace(val artifacts: WorkspaceArtifacts, val end: Long?, val directory: String?) {
    suspend fun audio(path: String): Uri? = withContext(Dispatchers.IO) {
        val relative = artifacts.resolveLink(path, artifacts.changedFiles(end), directory) ?: return@withContext null
        if (relative.substringAfterLast('.').lowercase() !in setOf("mp3","wav","ogg","opus","m4a","aac","flac","amr","mp4")) return@withContext null
        Uri.fromFile(WorkspaceFiles.resolve(artifacts.root,relative))
    }
}
internal val LocalAudioWorkspace = staticCompositionLocalOf<AudioWorkspace?> { null }

private fun clock(ms: Int) = "%d:%02d".format(ms/60000,(ms/1000)%60)

@Composable
internal fun LocalAudioCard(audio: ReplyWidget.Audio) {
    val workspace = LocalAudioWorkspace.current
    val context = LocalContext.current
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    var source by remember(audio,workspace) { mutableStateOf<Uri?>(null) }
    var error by remember(audio) { mutableStateOf("") }
    var transcript by remember(audio) { mutableStateOf("") }
    var prompt by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var status by remember { mutableStateOf("") }
    var percent by remember { mutableIntStateOf(0) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember { mutableStateOf(false) }
    var duration by remember { mutableIntStateOf(0) }
    var position by remember { mutableIntStateOf(0) }
    fun clear() {
        player?.release(); player = null; playing = false; duration = 0; position = 0
    }
    DisposableEffect(audio,workspace) { onDispose { job?.cancel(); clear() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (playing) { player?.pause(); playing = false } }
    fun prepare(uri: Uri) {
        clear()
        source = uri
        error = ""
        transcript = ""
        try {
            val p = MediaPlayer()
            player = p
            p.setDataSource(context, uri)
            p.setOnPreparedListener { if (it === player) { duration = it.duration; if (duration <= 0) error = "无法读取时长，请换一个音频" } }
            p.setOnCompletionListener { if (it === player) { playing = false; position = 0; it.seekTo(0) } }
            p.setOnErrorListener { item,_,_ ->
                if (item === player) { clear(); error = "无法播放，请检查音频格式或重新选择" }
                true
            }
            p.prepareAsync()
        } catch (_: Exception) { clear(); error = "无法打开音频，请重新选择" }
    }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && uri.scheme == "content") prepare(uri)
    }
    fun transcribe(file: Uri? = null) {
        val uri = source ?: return
        if (job != null) return
        error = ""
        percent = 0
        job = scope.launch {
            try {
                if (!OfflineTranscript.available(context)) {
                    status = "安装识别包"
                    OfflineTranscript.install(context,file) { percent = it }
                }
                status = "正在转录"
                percent = 0
                transcript = OfflineTranscript.recognize(context,uri) { percent = it }
                if (transcript.isBlank()) error = "未识别出中文语音"
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: LinkageError) { error = "此设备无法载入离线识别引擎" }
            catch (_: Exception) { error = if (!OfflineTranscript.available(context)) "识别包安装失败，请检查网络、文件和剩余空间" else "转录失败，请检查音频格式" }
            finally { status = ""; job = null }
        }
    }
    val model = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it?.scheme == "content") transcribe(it) }
    LaunchedEffect(playing,player) {
        while (playing) { position = player?.currentPosition ?: 0; delay(250) }
    }
    if (source == null) {
        Text(audio.path ?: audio.fallback,style = DshType.s14,color = c.labelSecondary, maxLines = 1,overflow = TextOverflow.MiddleEllipsis)
        if (workspace != null && audio.path != null) DButton("载入音频",{
            scope.launch {
                val found = runCatching { workspace.audio(audio.path) }.getOrNull()
                if (found != null) prepare(found) else error = "工作区音频不可用，请手动选择"
            }
        },size = BtnSize.Sm)
    } else if (duration > 0) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DButton(if (playing) "暂停" else "播放", {
                val p = player ?: return@DButton
                if (playing) p.pause() else p.start()
                playing = !playing
            },size = BtnSize.Sm)
            Slider(position.toFloat(), { position = it.toInt() }, Modifier.weight(1f),
                valueRange = 0f..duration.toFloat(), onValueChangeFinished = { player?.seekTo(position) })
            Text("${clock(position)} / ${clock(duration)}",style = DshType.xxs12,color = c.labelSecondary)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        DButton(if (source == null) "选择音频" else "换一个", { choose.launch(arrayOf("audio/*")) },size = BtnSize.Sm,
            variant = BtnVariant.Outline,enabled = job == null)
        Spacer(Modifier.weight(1f))
        if (job != null) DButton("停止",{ job?.cancel() },variant = BtnVariant.Ghost,size = BtnSize.Sm)
        else if (duration > 0 && transcript.isBlank()) DButton("离线转录",{
            if (OfflineTranscript.available(context)) transcribe() else prompt = true
        },size = BtnSize.Sm)
    }
    if (status.isNotEmpty()) {
        Text("$status  $percent%",color = c.labelSecondary,style = DshType.xs13)
        LinearProgressIndicator(progress = { percent / 100f },modifier = Modifier.fillMaxWidth())
    }
    if (error.isNotEmpty()) Text(error,style = DshType.s14,color = c.error)
    if (transcript.isNotEmpty()) {
        var show by remember(transcript) { mutableStateOf(false) }
        Text(transcript,style = DshType.s14,color = c.labelPrimary,maxLines = if (show) Int.MAX_VALUE else 6,overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically) {
            DButton("复制", { copyText(context,transcript) }, size = BtnSize.Sm,variant = BtnVariant.Ghost)
            DButton(if (show) "收起" else "展开",{ show = !show },size = BtnSize.Sm,variant = BtnVariant.Ghost)
            Spacer(Modifier.weight(1f)); WidgetDraftButton(transcript)
        }
    }
    if (prompt) DDialog({ prompt = false },"中文离线转录",buttons = {
        DButton("取消",{ prompt = false },variant = BtnVariant.Ghost,size = BtnSize.Sm)
        DButton("本地导入",{ prompt = false; model.launch(arrayOf("application/zip","application/octet-stream","application/x-zip-compressed")) },
            variant = BtnVariant.Outline,size = BtnSize.Sm)
        DButton("下载",{ prompt = false; transcribe() }, size = BtnSize.Sm)
    }) { Text("首次使用需下载约 42 MB 的 Vosk 中文识别包，也可导入 ${OfflineTranscript.name}.zip。音频仅在本机处理。",color = c.labelPrimary,style = DshType.s14) }
}
