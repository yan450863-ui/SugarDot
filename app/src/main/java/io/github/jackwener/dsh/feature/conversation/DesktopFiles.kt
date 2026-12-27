package io.github.jackwener.dsh.feature.conversation

import android.graphics.BitmapFactory
import android.text.format.Formatter
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.remote.*
import io.github.jackwener.dsh.feature.sessiondetails.DocumentKind
import io.github.jackwener.dsh.feature.sessiondetails.DocumentPreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.put

/** Keep preview state in the visible drawer only. Every read is scoped by the desktop plug-in. */
@Composable
internal fun ColumnScope.DesktopFiles(chat: DesktopChat, id: String, access: String?, folder: String,
    file: DesktopFile?, enter: (String) -> Unit, select: (DesktopFile) -> Unit, refresh: () -> Unit) {
    if (access != "available") {
        DesktopEmpty(stringResource(R.string.desktop_preview_locked), Modifier.weight(1f)) {
            DButton(stringResource(R.string.desktop_refresh), refresh, variant = BtnVariant.Outline)
        }
        return
    }
    fun path(name: String) = if (folder.isBlank()) name else "$folder/$name"
    val target = file?.let { path(it.name) } ?: folder
    key(folder, file) {
        var revision by remember { mutableIntStateOf(0) }
        var offset by remember { mutableIntStateOf(0) }
        var response by remember { mutableStateOf<DesktopReply?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        var loading by remember { mutableStateOf(true) }
        LaunchedEffect(offset, revision) {
            loading = true
            error = null
            try {
                val result = chat.request(if (file == null) "files" else "preview", id) {
                    put("path", target)
                    if (file == null) put("offset", offset)
                }
                if (file != null && result.document?.kind != file.kind) throw DesktopFailure("files-unavailable")
                response = if (offset == 0) result else result.copy(files =
                    (response?.files.orEmpty() + result.files).distinctBy { it.name })
            } catch (e: Exception) {
                error = desktopError(e)
                if (error in listOf("files-locked", "hidden", "locked")) { response = null; refresh() }
            } finally { loading = false }
        }
        Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.desktop_preview_label), style = DshType.xxs12, color = workMuted)
                Text("/$target", style = DshType.s14m, color = workInk, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
            }
            IconBtn(R.drawable.dsw_refresh_outline, { response = null; offset = 0; revision++ }, enabled = !loading,
                contentDescription = stringResource(R.string.desktop_refresh))
        }
        val data = response
        when {
            error != null -> DesktopEmpty(stringResource(when (error) {
                "files-locked" -> R.string.desktop_preview_locked
                "files-size" -> R.string.desktop_preview_size
                else -> R.string.desktop_preview_error
            }), Modifier.weight(1f)) {
                if (error != "files-size") DButton(stringResource(R.string.retry), { revision++ }, variant = BtnVariant.Outline)
            }
            data == null -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { Spinner(22.dp, workBlue) }
            data.document != null -> DesktopDocumentBody(data.document, file?.name.orEmpty())
            else -> LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(data.files, key = { it.name }) { item ->
                    val directory = item.kind == "folder"
                    WorkCard(Modifier.pressable({ if (directory) enter(path(item.name)) else select(item) }, Radius.lg)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            DIcon(if (directory) R.drawable.dsw_folder_open_outline else R.drawable.dsw_flat_list_outline,
                                size = 19.dp, tint = if (directory) workBlue else workMuted)
                            Text(item.name, Modifier.weight(1f), color = workInk, style = DshType.s14m, maxLines = 2,
                                overflow = TextOverflow.MiddleEllipsis)
                            if (directory) DIcon(R.drawable.dsw_chevron_right_outline, size = 13.dp, tint = workMuted)
                            else Text(Formatter.formatShortFileSize(LocalContext.current, item.size), color = workMuted, style = DshType.xxs12)
                        }
                    }
                }
                if (data.files.isEmpty()) item { Text(stringResource(R.string.desktop_preview_empty), color = workMuted) }
                if (data.limited) item { Text(stringResource(R.string.desktop_preview_limited), color = workMuted) }
                data.next?.takeIf { it > offset && it <= 5000 }?.let { next -> item {
                    DButton(stringResource(if (loading) R.string.loading else R.string.desktop_preview_more),
                        { offset = next }, Modifier.fillMaxWidth(), BtnVariant.Ghost, enabled = !loading)
                } }
            }
        }
    }
}

@Composable
private fun ColumnScope.DesktopDocumentBody(document: DesktopDocument, name: String) {
    val body = document.content
    if (document.truncated) Text(stringResource(R.string.desktop_preview_limited), style = DshType.xxs12, color = workMuted)
    when (document.kind) {
        "text" -> {
            // No HTML execution or automatic network loads. Bound layout work for minified files.
            val chunks = remember(body) { body.chunked(4096) }
            SelectionContainer(Modifier.weight(1f)) {
                LazyColumn(Modifier.fillMaxSize().padding(8.dp)) {
                    items(chunks) { Text(it, color = workInk, style = DshType.xs13) }
                }
            }
        }
        "pdf" -> {
            val stream = remember(body) { { previewBytes(body).inputStream() } }
            DocumentPreview(DocumentKind.Pdf, null, stream)
        }
        "image" -> {
            val result by produceState<Result<android.graphics.Bitmap>?>(null, body) {
                value = withContext(Dispatchers.Default) { runCatching {
                    val bytes = previewBytes(body)
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    require(options.outWidth in 1..32768 && options.outHeight in 1..32768)
                    options.inJustDecodeBounds = false
                    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 2048) {
                        options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
                    }
                    requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
                } }
            }
            val image = result?.getOrNull()
            if (image != null) Image(image.asImageBitmap(), name, Modifier.fillMaxSize()
                .imageZoom(image, image.width.toFloat() / image.height), contentScale = ContentScale.Fit)
            else if (result != null) Text(stringResource(R.string.desktop_preview_error), color = workMuted)
            else Spinner(22.dp, workBlue)
        }
        else -> Text(stringResource(R.string.desktop_preview_error), color = workMuted)
    }
}

private fun previewBytes(body: String): ByteArray {
    require(body.length in 1..2 * 1024 * 1024)
    return Base64.decode(body, Base64.NO_WRAP)
}
