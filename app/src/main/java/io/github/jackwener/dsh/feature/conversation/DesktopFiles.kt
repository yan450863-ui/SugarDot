package io.github.jackwener.dsh.feature.conversation

import android.text.format.Formatter
import android.util.Base64
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.remote.*
import io.github.jackwener.dsh.core.workspace.WorkspaceText
import io.github.jackwener.dsh.feature.sessiondetails.ReadOnlyDocument
import io.github.jackwener.dsh.feature.sessiondetails.ReadOnlyFilePreview
import io.github.jackwener.dsh.feature.sessiondetails.documentKind
import io.github.jackwener.dsh.feature.sessiondetails.officeText
import java.io.File
import java.util.UUID
import kotlinx.serialization.json.put

@Composable
internal fun rememberDesktopFileOpener(chat: DesktopChat, id: String, access: String?, downloads: Boolean): (String) -> Unit {
    val context = LocalContext.current
    var link by remember(chat, id, access) { mutableStateOf<String?>(null) }
    var selected by remember(chat, id, access) { mutableStateOf<DesktopFile?>(null) }
    LaunchedEffect(chat, id, access, link) {
        val target = link ?: return@LaunchedEffect
        try {
            if (access == "available") {
                selected = chat.request("files", id) { put("link", target) }.files.singleOrNull()?.takeIf { it.path != null }
            }
        } catch (e: Exception) {
            desktopError(e)
        }
        if (selected == null) {
            val message = if (access == "grant") R.string.desktop_preview_locked else R.string.desktop_preview_error
            android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
        }
        link = null
    }
    selected?.let { DesktopFilePreview(chat, id, checkNotNull(it.path), it, downloads) { selected = null } }
    return remember(chat, id, access) { { link = it } }
}

internal fun DesktopFile.pathIn(folder: String): String = path ?: if (folder.isEmpty()) name else "$folder/$name"

/** Keep preview state in the visible drawer only. Every read is scoped by the desktop plug-in. */
@Composable
internal fun ColumnScope.DesktopFiles(chat: DesktopChat, id: String, access: String?, folder: String,
    file: DesktopFile?, downloads: Boolean, enter: (String) -> Unit, select: (DesktopFile?) -> Unit, refresh: () -> Unit) {
    if (access != "available") {
        DesktopEmpty(stringResource(R.string.desktop_preview_locked), Modifier.weight(1f)) {
            DButton(stringResource(R.string.desktop_refresh), refresh, variant = BtnVariant.Outline)
        }
        return
    }
    file?.let {
        DesktopFilePreview(chat, id, it.pathIn(folder), it, downloads, onClose = { select(null) })
    }
    key(folder) {
        var revision by remember { mutableIntStateOf(0) }
        var offset by remember { mutableIntStateOf(0) }
        var response by remember { mutableStateOf<DesktopReply?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        var loading by remember { mutableStateOf(true) }
        LaunchedEffect(offset, revision) {
            loading = true
            error = null
            try {
                val result = chat.request("files", id) {
                    put("path", folder)
                    put("offset", offset)
                    if (downloads) put("downloads", 1)
                }
                response = if (offset == 0) result else result.copy(files =
                    (response?.files.orEmpty() + result.files).distinctBy { it.name })
            } catch (e: Exception) {
                error = desktopError(e)
                if (error in listOf("files-locked", "hidden", "locked")) { response = null; refresh() }
            } finally { loading = false }
        }
        Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(if (downloads) R.string.desktop_shared_files else R.string.desktop_preview_label), style = DshType.xxs12, color = workMuted)
                val location = when {
                    folder == "@drives" -> stringResource(R.string.pc_drives)
                    folder.startsWith("@drives/") -> folder.removePrefix("@drives/").let { it.take(1) + ":/" + it.drop(2) }
                    else -> "/$folder"
                }
                Text(location, style = DshType.s14m, color = workInk, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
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
            else -> LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (data.drives && folder.isEmpty()) item {
                    DButton(stringResource(R.string.pc_drives), { enter("@drives") }, Modifier.fillMaxWidth(), BtnVariant.Outline)
                }
                items(data.files, key = { it.name }) { item ->
                    val directory = item.kind == "folder"
                    WorkCard(Modifier.pressable({ if (directory) enter(item.pathIn(folder)) else select(item) }, Radius.lg)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            DIcon(if (directory) R.drawable.dsw_folder_open_outline else R.drawable.dsw_flat_list_outline,
                                size = 19.dp, tint = if (directory) workBlue else workMuted)
                            Text(item.name, Modifier.weight(1f), color = workInk, style = DshType.s14m, maxLines = 2,
                                overflow = TextOverflow.MiddleEllipsis)
                            if (directory) DIcon(R.drawable.dsw_chevron_right_outline, size = 13.dp, tint = workMuted)
                            else {
                                Text(Formatter.formatShortFileSize(LocalContext.current, item.size), color = workMuted, style = DshType.xxs12)
                                if (downloads) DesktopDownloadButton(chat, id, item.pathIn(folder))
                            }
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
internal fun DesktopFilePreview(chat: DesktopChat, id: String, path: String, file: DesktopFile,
                               downloads: Boolean, onClose: () -> Unit) = key(chat, id, path) {
    val cache = LocalContext.current.cacheDir
    val local = remember { File(cache, "sd-preview-${UUID.randomUUID()}") }
    DisposableEffect(local) { onDispose { local.delete() } }
    ReadOnlyFilePreview(file.name, local, onClose, menuActions = { closeMenu ->
        if (downloads) DesktopDownloadButton(chat, id, path, closeMenu)
    }) {
        val name = file.name
        fun text(body: String, truncated: Boolean = false) =
            ReadOnlyDocument(name, "text/plain", WorkspaceText(body, null, true, truncated))
        if (file.kind == "text" || !downloads) {
            val doc = chat.request("preview", id) {
                put("path", path)
                if (downloads) put("render", 1)
            }.document
            require(doc != null && doc.kind == file.kind)
            if (doc.kind == "text") return@ReadOnlyFilePreview text(doc.content, doc.truncated)
            local.writeBytes(previewBytes(doc.content))
        } else {
            val ext = name.substringAfterLast('.').lowercase()
            val office = ext == "docx" || ext == "pptx"
            if (file.size > 64L * 1024 * 1024 ||
                (!office && file.kind != "image" && documentKind(name, "") == null)) {
                return@ReadOnlyFilePreview ReadOnlyDocument(name, "application/octet-stream", null)
            }
            local.outputStream().use { chat.download(id, path, it, previewOnly = true) { _, _ -> } }
            if (office) return@ReadOnlyFilePreview text(officeText(local, ext == "pptx"))
        }
        ReadOnlyDocument(name, if (file.kind == "image") "image/*" else "application/octet-stream", null, local)
    }
}

internal fun previewBytes(body: String): ByteArray {
    require(body.length in 1..2 * 1024 * 1024)
    return Base64.decode(body, Base64.NO_WRAP)
}
