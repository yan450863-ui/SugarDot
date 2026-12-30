package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.remote.*
import io.github.jackwener.dsh.core.workspace.AgentExport
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put

@HiltViewModel
internal class DesktopDownloads @Inject constructor(private val export: AgentExport) : ViewModel() {
    var active by mutableStateOf<Triple<DesktopChat,String,String>?>(null)
        private set
    var percent by mutableIntStateOf(0)
        private set
    private var job: Job? = null

    fun start(key: Triple<DesktopChat,String,String>, done: (String?) -> Unit) {
        if (active != null) return
        val (chat,id,path) = key
        active = key
        percent = 0
        job = viewModelScope.launch {
            try {
                val saved = export.receiveDesktopFile(lanName(path)) { stream ->
                    chat.download(id, path, stream) { n, size ->
                        percent = if (size > 0) (100.0 * n / size).toInt() else 100
                    }
                }
                done(saved)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                done(null)
            } finally { active = null }
        }
    }
    fun cancel() { job?.cancel() }
}

@Composable
internal fun DesktopDownloadButton(chat: DesktopChat, id: String, path: String) {
    val model: DesktopDownloads = hiltViewModel()
    val key = Triple(chat,id,path)
    val active = model.active == key
    val notice = LocalFeedback.current
    val saved = stringResource(R.string.saved)
    val failure = stringResource(R.string.desktop_download_error)
    if (active) Text("${model.percent}%", style = DshType.xxs12, color = workBlue)
    IconBtn(if (active) R.drawable.dsw_close_outline else R.drawable.dsw_download_outline,
        onClick = {
            if (active) model.cancel()
            else model.start(key) { result -> notice?.show(if (result == null) failure else "$saved · $result", error = result == null) }
        }, contentDescription = stringResource(if (active) R.string.cancel else R.string.desktop_download),
        enabled = model.active == null || active, tint = workBlue, size = 44.dp, iconSize = 19.dp)
}

@Composable
internal fun DesktopAttachmentCard(chat: DesktopChat, id: String, file: DesktopFile) {
    val path = file.path ?: return
    var open by remember(chat, id, path) { mutableStateOf(false) }
    val thumbnail by produceState<Pair<DesktopDocument, ByteArray>?>(null, chat, id, path) {
        if (file.kind == "image") value = runCatching {
            chat.request("preview", id) { put("path", path) }.document?.takeIf { it.kind == "image" }?.let {
                it to previewBytes(it.content)
            }
        }.getOrNull()
    }
    val image = thumbnail
    WorkCard(Modifier.fillMaxWidth().pressable({ open = true }, Radius.lg)) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (image != null) AsyncImage(image.second, null,
                Modifier.size(44.dp), contentScale = ContentScale.Crop)
            else DIcon(R.drawable.dsw_flat_list_outline, size = 18.dp, tint = workBlue)
            Text(file.name, Modifier.weight(1f).padding(horizontal = 10.dp), style = DshType.s14m,
                color = workInk, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
            DesktopDownloadButton(chat, id, path)
        }
    }
    if (open) Dialog(onDismissRequest = { open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Dsh.colors.bgModule).safeDrawingPadding().padding(horizontal = 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(R.drawable.dsw_close_outline, { open = false }, contentDescription = stringResource(R.string.cancel))
                Text(file.name, Modifier.weight(1f), color = workInk, style = DshType.s14m, maxLines = 2,
                    overflow = TextOverflow.MiddleEllipsis)
                DesktopDownloadButton(chat, id, path)
            }
            val result by produceState<Result<DesktopDocument>?>(null, chat, id, path) {
                if (file.kind == "text") value = runCatching {
                    requireNotNull(chat.request("preview", id) { put("path", path); put("render", 1) }.document)
                }
            }
            val doc = result?.getOrNull()
            when {
                doc != null -> DesktopDocumentBody(doc, file.name)
                image != null -> DesktopDocumentBody(image.first, file.name)
                file.kind != "text" -> DesktopBinaryPreview(chat, id, path, file)
                result != null -> Text(stringResource(if ((result?.exceptionOrNull() as? DesktopFailure)?.reason == "files-size")
                    R.string.desktop_download_view else R.string.desktop_preview_error), color = workMuted)
                else -> Spinner(22.dp, workBlue)
            }
        }
    }
}
