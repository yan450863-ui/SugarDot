package io.github.jackwener.dsh.feature.conversation

import android.content.Intent
import android.content.ClipData
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.jackwener.dsh.feature.sessiondetails.AgentExportModel
import io.github.jackwener.dsh.feature.sessiondetails.AgentFolderDialog
import io.github.jackwener.dsh.feature.sessiondetails.rememberAgentFolderPicker
import io.github.jackwener.dsh.feature.sessiondetails.FileOpeningPicker
import io.github.jackwener.dsh.feature.sessiondetails.openOtherApp
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.layout.ContentScale
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.copyText
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.platform.WorkspaceProvider
import io.github.jackwener.dsh.feature.sessiondetails.workspaceFileIntent
import kotlinx.coroutines.CancellationException
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.model.ImageData
import com.mikepenz.markdown.model.ImageTransformer
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.LocalDshMarkdownImages
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.SavedBrowserAttachment
import io.github.jackwener.dsh.core.workspace.WorkspaceFiles
import io.github.jackwener.dsh.core.workspace.WorkspaceChangeSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal class WorkspaceArtifacts(
    val binding: io.github.jackwener.dsh.core.workspace.WorkspaceBinding,
    private val changesByTurn: Map<Long, WorkspaceChangeSet>,
    private val request: (String, Boolean) -> Unit,
) {
    val sessionId = binding.sessionId
    val rootPath = binding.rootPath
    fun open(path: String, preview: Boolean = false) = request(path, preview)
    var fileRevision by mutableStateOf(0)
    val root = File(rootPath)

    fun changes(endedAt: Long?): WorkspaceChangeSet? = endedAt?.let(changesByTurn::get)

    fun changedFiles(endedAt: Long?): List<String> = changes(endedAt)?.changes.orEmpty()
        .filter { it.kind == "added" || it.kind == "modified" }.map { it.relativePath }

    fun resolveLink(link: String, changedFiles: List<String>, workingDirectory: String?): String? =
        WorkspaceArtifactPaths.resolveLink(root, link, changedFiles, workingDirectory)
}

@Composable
internal fun WorkspaceReplyLinks(artifacts: WorkspaceArtifacts, endedAt: Long?, workingDirectory: String?, content: @Composable () -> Unit) {
    val previous = LocalUriHandler.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val images = remember(artifacts, endedAt, workingDirectory) { WorkspaceImageTransformer(artifacts, endedAt, workingDirectory) }
    val audio = remember(artifacts, endedAt, workingDirectory) {
        AudioWorkspace(artifacts, endedAt, workingDirectory)
    }
    CompositionLocalProvider(LocalAudioWorkspace provides audio, LocalDshMarkdownImages provides images, LocalUriHandler provides object : UriHandler {
        override fun openUri(uri: String) {
            if (!WorkspaceArtifactPaths.isLocalLink(uri)) {
                if (!uri.startsWith('#')) previous.openUri(uri)
                return
            }
            scope.launch {
                val path = withContext(Dispatchers.IO) {
                    artifacts.resolveLink(uri, artifacts.changedFiles(endedAt), workingDirectory)
                }
                if (path == null) Toast.makeText(context, R.string.sd_file_unavailable, Toast.LENGTH_SHORT).show()
                else artifacts.open(path)
            }
        }
    }, content = content)
}

private class WorkspaceImageTransformer(
    private val artifacts: WorkspaceArtifacts,
    private val endedAt: Long?,
    private val workingDirectory: String?,
) : ImageTransformer {
    @Composable
    override fun transform(link: String): ImageData? {
        val path by key(artifacts.sessionId, artifacts.rootPath, artifacts.changedFiles(endedAt), workingDirectory, link) {
            produceState<String?>(null) {
                value = withContext(Dispatchers.IO) {
                    artifacts.resolveLink(link, artifacts.changedFiles(endedAt), workingDirectory)?.takeIf(::isWorkspaceImagePath)
                }
            }
        }
        val source = path ?: return null
        val painter = workspaceImagePainter(artifacts, source) ?: return null
        return ImageData(painter, modifier = Modifier.clickable { artifacts.open(source) }, contentDescription = source.substringAfterLast('/'))
    }

}

@Composable
internal fun workspaceTurnFiles(
    artifacts: WorkspaceArtifacts, replies: List<Block.Text>, endedAt: Long?, workingDirectory: String?,
    browserAttachments: List<SavedBrowserAttachment> = emptyList(),
): List<TurnFile> {
    val changedFiles = artifacts.changedFiles(endedAt)
    val downloads = browserAttachments.filter { it.rootPath == artifacts.rootPath }.map { it.relativePath }
    // Reset immediately on a new workspace so an asynchronous lookup never exposes old file targets.
    val files by key(artifacts.sessionId, artifacts.rootPath, artifacts.fileRevision, endedAt, changedFiles, replies, workingDirectory, downloads) {
        produceState(emptyList<TurnFile>()) {
            value = withContext(Dispatchers.IO) {
                val shared = WorkspaceArtifactPaths.sharedFiles(artifacts.root, replies.map { it.text }, changedFiles, workingDirectory)
                (downloads + shared).distinct().mapNotNull { path ->
                    val file = runCatching { WorkspaceFiles.resolve(artifacts.root, path) }.getOrNull()
                    file?.takeIf { it.isFile && it.canRead() }?.let { TurnFile(path, it.length(), WorkspaceProvider.mimeOf(it)) }
                }
            }
        }
    }
    return files
}

@Composable
internal fun TurnFileList(files: List<TurnFile>, artifacts: WorkspaceArtifacts) {
    if (files.isEmpty()) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showAll by rememberSaveable(artifacts.sessionId, artifacts.rootPath) { mutableStateOf(false) }
    var selected by remember(files, artifacts.rootPath) { mutableStateOf(emptySet<String>()) }
    var exporting by remember(artifacts.binding) { mutableStateOf(emptyList<String>()) }
    val title = stringResource(R.string.sd_turn_files) + " · ${files.size}"
    fun close() { showAll = false; selected = emptySet() }
    fun toggle(path: String) { selected = if (path in selected) selected - path else selected + path }
    fun send(paths: List<String>, share: Boolean) {
        scope.launch {
            try {
                val targets = withContext(Dispatchers.IO) {
                    paths.map { path ->
                        val file = WorkspaceFiles.resolve(artifacts.root, path)
                        if (!file.isFile) throw java.io.FileNotFoundException()
                        if (!file.canRead()) throw SecurityException()
                        WorkspaceProvider.mimeOf(file) to WorkspaceFiles.uriFor(context, artifacts.root, path)
                    }
                }
                val (mime, uri) = targets.first()
                val name = paths.first().substringAfterLast('/')
                if (!share) context.openOtherApp(name, mime, uri)
                else {
                    val intent = if (targets.size == 1) workspaceFileIntent(context, name, mime, uri, true)
                    else Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                        type = targets.map { it.first }.distinct().singleOrNull() ?: "*/*"
                        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(targets.map { it.second }))
                        clipData = ClipData.newRawUri(name, uri).apply {
                            targets.drop(1).forEach { addItem(ClipData.Item(it.second)) }
                        }
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, context.getString(R.string.sd_share)))
                }
                close()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                val message = when (failure) {
                    is android.content.ActivityNotFoundException -> R.string.file_no_app
                    is java.io.FileNotFoundException -> R.string.sd_file_unavailable
                    else -> R.string.file_access_error
                }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }
    @Composable fun fileRow(file: TurnFile) {
        TurnFileRow(file, artifacts, selected.isNotEmpty(), file.path in selected,
            onOpen = { preview ->
                if (selected.isNotEmpty()) toggle(file.path)
                else { close(); artifacts.open(file.path, preview) }
            },
            onSelect = { showAll = true; toggle(file.path) },
            onSend = { send(listOf(file.path), it) }, onExport = { exporting = listOf(file.path) })
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, Modifier.padding(bottom = 2.dp), style = DshType.xxs12, color = Dsh.colors.labelSecondary)
        for (file in files.take(INLINE_FILE_COUNT)) key(file.path) { fileRow(file) }
        if (files.size > INLINE_FILE_COUNT) DButton(stringResource(R.string.sd_show_all), { showAll = true },
            size = BtnSize.Sm, variant = BtnVariant.Ghost)
    }
    if (showAll) {
        DDialog(::close, if (selected.isEmpty()) title else stringResource(R.string.file_selected, selected.size), buttons = {
            DButton(stringResource(R.string.sd_close), ::close, variant = BtnVariant.Outline, size = BtnSize.Sm)
            if (selected.isNotEmpty()) {
                DButton(stringResource(R.string.sd_share), { send(selected.toList(), true) }, variant = BtnVariant.Outline, size = BtnSize.Sm)
                DButton(stringResource(R.string.file_export), { exporting = selected.toList() }, size = BtnSize.Sm)
            }
        }) {
            if (selected.isNotEmpty()) DButton(stringResource(R.string.file_all), { selected = files.map { it.path }.toSet() },
                size = BtnSize.Sm, variant = BtnVariant.Ghost)
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(files, key = { it.path }) { file -> fileRow(file) }
            }
        }
    }
    if (exporting.isNotEmpty()) TurnFileExport(artifacts, exporting) { success ->
        exporting = emptyList()
        if (success) close()
    }
}

@Composable
private fun TurnFileExport(artifacts: WorkspaceArtifacts, paths: List<String>, done: (Boolean) -> Unit) {
    val context = LocalContext.current
    val model: AgentExportModel = hiltViewModel()
    var choosing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var grant by remember { mutableStateOf<Triple<android.net.Uri, Int, Boolean>?>(null) }
    val picker = rememberAgentFolderPicker({ uri, flags, create -> grant = Triple(uri, flags, create) }, { error = it })
    androidx.compose.runtime.LaunchedEffect(grant) {
        var count = 0
        try {
            if (grant == null) model.export.initializeDefault()
            val target = grant?.let { model.grant(it.first, it.second, it.third) } ?: model.export.destination()
            if (target == null) { choosing = true; return@LaunchedEffect }
            choosing = false
            var saved = ""
            for (path in paths) {
                saved = model.export.export(artifacts.sessionId, path, artifacts.binding, expectedDestination = target)
                count++
            }
            val message = if (count == 1) context.getString(R.string.agent_export_saved, saved)
                else context.getString(R.string.file_exported, count, target.label)
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            done(true)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            val reason = failure.localizedMessage ?: context.getString(R.string.agent_export_failed)
            Toast.makeText(context, context.getString(R.string.file_partial, count, paths.size, reason), Toast.LENGTH_LONG).show()
            done(false)
        }
    }
    if (choosing) AgentFolderDialog(null, error, false, picker) { done(false) }
    else DDialog({}, stringResource(R.string.agent_export_copy), buttons = {}) {
        androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

private const val INLINE_FILE_COUNT = 3

internal data class TurnFile(val path: String, val bytes: Long, val mime: String)

internal fun changeSummary(changes: WorkspaceChangeSet): String? {
    val counts = changes.changes.groupingBy { it.kind }.eachCount()
    val parts = listOfNotNull(
        counts["added"]?.let { "+$it" },
        counts["deleted"]?.let { "−$it" },
        counts["modified"]?.let { if (it == 1) "修改" else "修改$it" },
    )
    if (parts.isEmpty()) return null
    val prefix = if (changes.partial) "≈文件" else "文件"
    return prefix + (if (parts.first().startsWith("修改")) "" else " ") + parts.joinToString(" ")
}

@Composable
private fun TurnFileRow(file: TurnFile, artifacts: WorkspaceArtifacts, selecting: Boolean, selected: Boolean,
                        onOpen: (Boolean) -> Unit, onSelect: () -> Unit, onSend: (Boolean) -> Unit, onExport: () -> Unit) {
    val context = LocalContext.current
    val colors = Dsh.colors
    val name = file.path.substringAfterLast('/')
    val ext = name.substringAfterLast('.', "").uppercase().takeIf { it.length in 1..10 } ?: "文件"
    var menu by remember(artifacts.rootPath, file.path) { mutableStateOf(false) }
    var defaults by remember { mutableStateOf(false) }
    if (defaults) FileOpeningPicker(name) { defaults = false }
    Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).clip(Radius.lg).background(if (selected) colors.selectedFill else colors.bgModule)
        .pressable({ onOpen(false) }, Radius.lg, onLongClick = onSelect, onClickLabel = if (selecting) null else stringResource(R.string.sd_open))
        .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        val painter = if (isWorkspaceImagePath(file.path)) workspaceImagePainter(artifacts, file.path) else null
        if (painter != null) Image(painter, null, Modifier.size(38.dp).clip(Radius.sm), contentScale = ContentScale.Crop)
        else Box(Modifier.size(38.dp).clip(Radius.sm).background(colors.link.copy(alpha = .09f)), contentAlignment = Alignment.Center) {
            val icon = when (ext) {
                "ZIP", "TAR", "GZ", "7Z", "RAR" -> R.drawable.dsw_archive_outline
                "MP4", "MOV", "MP3", "WAV", "WEBM" -> R.drawable.dsw_play_outline
                "KT", "PY", "JS", "TS", "JSON", "CSS", "HTML", "XML", "SH" -> R.drawable.dsw_code_outline
                else -> R.drawable.dsw_browse_outline
            }
            DIcon(icon, size = 20.dp, tint = colors.link)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name, style = DshType.s14m, color = colors.labelPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Text("$ext · ${Formatter.formatShortFileSize(context, file.bytes)}", style = DshType.xxs12,
                color = colors.labelSecondary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        }
        if (selecting) androidx.compose.material3.Checkbox(checked = selected, onCheckedChange = { onSelect() })
        else Box {
            IconBtn(R.drawable.dsw_ellipsis_outline, { menu = true }, contentDescription = stringResource(R.string.sd_file_actions) + " · $name")
            DMenu(menu, { menu = false }) {
                MenuItem(stringResource(R.string.sd_open), { menu = false; onOpen(false) }, R.drawable.dsw_folder_open_outline)
                val previewable = io.github.jackwener.dsh.feature.sessiondetails.canPreviewFile(name, file.mime,
                    file.mime.startsWith("text/") || ext.lowercase() in io.github.jackwener.dsh.feature.sessiondetails.previewTextExtensions)
                if (previewable) MenuItem(stringResource(R.string.file_preview_once), { menu = false; onOpen(true) }, R.drawable.dsw_inspect_outline)
                MenuItem(stringResource(R.string.file_other), { menu = false; onSend(false) }, R.drawable.dsw_browse_outline)
                MenuItem(stringResource(R.string.file_export), { menu = false; onExport() }, R.drawable.dsw_download_outline)
                MenuItem(stringResource(R.string.sd_share), { menu = false; onSend(true) }, R.drawable.dsw_share_outline)
                if (ext != "APK" && name.substringAfterLast('.', "").isNotEmpty())
                    MenuItem(stringResource(R.string.file_open_default), { menu = false; defaults = true })
                MenuItem(stringResource(R.string.file_copy_path), { menu = false; copyText(context, file.path) }, R.drawable.dsw_copy_outline,
                    description = file.path)
            }
        }
    }
}
