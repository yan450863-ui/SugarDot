package io.github.jackwener.dsh.feature.sessiondetails

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.tools.hasAllFilesAccess
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.CapsulePreview
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.CapsuleMenuItem as MenuItem
import io.github.jackwener.dsh.core.designsystem.copyText
import io.github.jackwener.dsh.core.platform.WorkspaceProvider
import io.github.jackwener.dsh.core.workspace.AgentExportDestination
import io.github.jackwener.dsh.core.workspace.WorkspaceBinding
import io.github.jackwener.dsh.core.workspace.WorkspaceFileEntry
import io.github.jackwener.dsh.core.workspace.WorkspaceRepository
import io.github.jackwener.dsh.core.workspace.WorkspaceText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException

internal enum class PreviewFormat(val defaultRender: Boolean) { Markdown(true), Svg(true), Html(false), Csv(true), Tsv(true) }

private data class FilePreview(val entry: WorkspaceFileEntry, val file: File, val text: WorkspaceText?, val mime: String) {
    val format = previewFormat(file.name, mime)
}

internal fun previewFormat(name: String, mime: String): PreviewFormat? = when {
    name.endsWith(".csv", true) || mime == "text/csv" -> PreviewFormat.Csv
    name.endsWith(".tsv", true) || mime == "text/tab-separated-values" -> PreviewFormat.Tsv
    mime == "image/svg+xml" || name.substringAfterLast('.', "").equals("svg", ignoreCase = true) -> PreviewFormat.Svg
    name.substringAfterLast('.', "").lowercase() in setOf("md", "markdown", "mdown") || mime == "text/markdown" -> PreviewFormat.Markdown
    name.substringAfterLast('.', "").lowercase() in setOf("html", "htm") || mime == "text/html" -> PreviewFormat.Html
    else -> null
}

/** A dialog over its caller, so closing it preserves the caller's list, scroll and draft. */
@Composable
internal fun WorkspaceFilePreview(
    repository: WorkspaceRepository,
    sessionId: String,
    rootPath: String,
    relativePath: String,
    ensureReady: suspend () -> Unit,
    onDismiss: () -> Unit,
    forcePreview: Boolean = false,
    onSplit: ((String) -> Unit)? = null,
    canMove: Boolean = false,
    onMoved: () -> Unit = {},
    onRename: ((WorkspaceFileEntry) -> Unit)? = null,
    onDelete: ((WorkspaceFileEntry) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exportModel: AgentExportModel = hiltViewModel()
    val missing = stringResource(R.string.sd_file_unavailable)
    var content by remember(sessionId, rootPath, relativePath) { mutableStateOf<FilePreview?>(null) }
    var error by remember(sessionId, rootPath, relativePath) { mutableStateOf<String?>(null) }
    var loading by remember(sessionId, rootPath, relativePath) { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }
    var choosingAgent by rememberSaveable(sessionId, rootPath, relativePath) { mutableStateOf(false) }
    var choosingOpening by remember { mutableStateOf(false) }
    var pickingForMove by rememberSaveable { mutableStateOf(false) }
    var moving by remember { mutableStateOf<AgentExportDestination?>(null) }
    var selectedRender by rememberSaveable(sessionId, rootPath, relativePath) { mutableStateOf<Boolean?>(null) }
    var selectedWrap by rememberSaveable(sessionId, rootPath, relativePath) { mutableStateOf<Boolean?>(null) }
    var browsers by remember(sessionId, rootPath, relativePath) { mutableStateOf<List<PreviewBrowser>>(emptyList()) }
    var agentError by remember(sessionId, rootPath, relativePath) { mutableStateOf<String?>(null) }
    var agentDestination by remember(sessionId, rootPath, relativePath) { mutableStateOf<String?>(null) }

    suspend fun checkRoot(): WorkspaceBinding {
        ensureReady()
        return repository.binding(sessionId)?.takeIf { it.rootPath == rootPath } ?: throw IOException(missing)
    }

    LaunchedEffect(sessionId, rootPath, relativePath, retry) {
        loading = true
        content = null
        error = null
        try {
            checkRoot()
            content = readPreview(repository, sessionId, relativePath, missing)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.localizedMessage ?: missing
        } finally {
            loading = false
        }
    }

    fun operate(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                checkRoot()
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.localizedMessage ?: missing
            } finally {
                busy = false
            }
        }
    }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK }?.let { destination ->
            operate { repository.export(sessionId, relativePath, destination) }
        }
    }
    fun exportToFolder(destination: AgentExportDestination? = null, grant: Triple<Uri, Int, Boolean>? = null, move: Boolean = false) {
        if (busy) return
        busy = true
        agentError = null
        agentDestination = null
        scope.launch {
            try {
                val binding = checkRoot()
                val target = when {
                    grant != null -> exportModel.grant(grant.first, grant.second, grant.third)
                    destination != null -> destination
                    else -> {
                        exportModel.export.initializeDefault()
                        exportModel.export.destination()
                    }
                }
                if (target == null) {
                    pickingForMove = move
                    choosingAgent = true
                    return@launch
                }
                if (move && destination == null) {
                    choosingAgent = false
                    moving = target
                    return@launch
                }
                agentDestination = exportModel.export.export(sessionId, relativePath, binding, move = move, expectedDestination = target)
                if (move) {
                    android.widget.Toast.makeText(context, context.getString(R.string.agent_export_saved, agentDestination), android.widget.Toast.LENGTH_LONG).show()
                    onMoved()
                    onDismiss()
                }
                choosingAgent = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                agentError = failure.localizedMessage ?: context.getString(R.string.agent_export_failed)
            } finally {
                busy = false
            }
        }
    }
    val launchAgentPicker = rememberAgentFolderPicker(
        onSelected = { uri, flags, create -> exportToFolder(grant = Triple(uri, flags, create), move = pickingForMove) },
        onError = { agentError = it },
    )
    val dismiss = { if (!busy) onDismiss() }
    val preview = content
    val mode = remember(sessionId, rootPath, relativePath, forcePreview) {
        if (forcePreview) FileOpening.Auto else context.fileOpening(relativePath.substringAfterLast('/'))
    }
    var showPreview by remember(sessionId, relativePath) { mutableStateOf(false) }
    fun exportCopy() = exportToFolder()
    fun copyAs(item: FilePreview) {
        try { exporter.launch(workspaceExportIntent(item.entry.name, item.mime)) }
        catch (failure: android.content.ActivityNotFoundException) { error = failure.localizedMessage ?: missing }
    }
    fun openExternally(item: FilePreview, once: Boolean = false) = operate {
        val uri = repository.uriFor(sessionId, relativePath)
        if (item.entry.name.endsWith(".apk", true)) context.installPackageFile(item.entry.name, uri)
        else context.openOtherApp(item.entry.name, item.mime, uri)
        if (once) onDismiss()
    }
    val text = preview?.text
    val browserMime = preview?.let { previewBrowserMime(it.entry.name, it.mime) }
    val format = preview?.format?.takeIf { text?.truncated == false }
    val render = format != null && (selectedRender ?: format.defaultRender)
    val wrap = selectedWrap ?: remember(text) { text == null || !prefersFixedPreviewLayout(text.text) }
    val colors = Dsh.colors
    val available = preview != null && canPreviewFile(preview.entry.name, preview.mime, text != null)
    if (loading) return
    if (preview != null && !showPreview && (mode != FileOpening.Auto || !available)) {
        val entry = preview.entry
        LaunchedEffect(preview, mode) {
            if (mode == FileOpening.External) openExternally(preview, once = true)
        }
        FileActionCard(entry.name, entry.size, preview.file, busy, dismiss, { openExternally(preview) }) {
            if (available) MenuItem(stringResource(R.string.file_preview_once), { showPreview = true }, R.drawable.dsw_inspect_outline, enabled = !busy)
            MenuItem(stringResource(R.string.agent_export_copy), ::exportCopy, R.drawable.dsw_download_outline, enabled = !busy)
            MenuItem(stringResource(R.string.file_copy_as), { copyAs(preview) }, R.drawable.dsw_copy_outline, enabled = !busy)
            if (canMove && !entry.isSymlink) MenuItem(stringResource(R.string.file_move), {
                exportToFolder(move = true)
            }, R.drawable.dsw_folder_open_outline, enabled = !busy)
            MenuItem(stringResource(R.string.sd_share), { operate {
                val uri = repository.uriFor(sessionId, relativePath)
                context.startActivity(Intent.createChooser(fileIntent(context, preview, uri, true), context.getString(R.string.sd_share)))
            } }, R.drawable.dsw_share_outline, enabled = !busy)
            if (preview.file.extension.isNotEmpty() && !entry.name.endsWith(".apk", true))
                MenuItem(stringResource(R.string.file_open_default), { choosingOpening = true }, enabled = !busy)
            onRename?.let { rename -> MenuItem(stringResource(R.string.sd_rename), { rename(entry) }, enabled = !busy) }
            onDelete?.let { delete -> MenuItem(stringResource(R.string.sd_delete), { delete(entry) }, danger = true, enabled = !busy) }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            (error ?: agentError)?.let { Text(it, style = DshType.xs13, color = colors.error) }
            agentDestination?.let { Text(stringResource(R.string.agent_export_saved, it), style = DshType.xs13) }
        }
    } else FilePreviewWindow(preview?.entry?.name ?: relativePath.substringAfterLast('/'), text != null, format != null,
        render, wrap, { selectedRender = it }, { selectedWrap = it }, dismiss, enabled = !busy,
        menuActions = { closeMenu ->
                    if (preview != null) {
                            fun menuAction(action: () -> Unit) = { closeMenu(); action() }
                            if (onSplit != null && format == PreviewFormat.Html && text != null) {
                                MenuItem(stringResource(R.string.html_split), menuAction { onSplit(text.text); onDismiss() }, R.drawable.dsw_inspect_outline)
                            }
                            if (text?.truncated == false) MenuItem(stringResource(R.string.file_preview_copy_source), menuAction { copyText(context, text.text) },
                                R.drawable.dsw_copy_outline)
                            MenuItem(stringResource(R.string.agent_export_copy), menuAction(::exportCopy), description = exportModel.export.destinationLabel())
                            if (preview.file.extension.isNotEmpty()) MenuItem(stringResource(R.string.file_open_default), menuAction { choosingOpening = true })
                            MenuItem(stringResource(if (browserMime == null) R.string.file_other else R.string.file_preview_open_browser), menuAction { operate {
                                val uri = repository.uriFor(sessionId, relativePath)
                                if (browserMime == null) context.openOtherApp(preview.entry.name, preview.mime, uri)
                                else browsers = previewBrowsers(context, uri, preview.entry.name, browserMime).also {
                                    if (it.isEmpty()) error = context.getString(R.string.file_preview_no_browser)
                                }
                            } }, icon = if (browserMime == null) null else R.drawable.dsw_globe_outline)
                            MenuItem(stringResource(R.string.sd_share), menuAction { operate {
                                val uri = repository.uriFor(sessionId, relativePath)
                                context.startActivity(Intent.createChooser(fileIntent(context, preview, uri, share = true), context.getString(R.string.sd_share)))
                            } })
                            MenuItem(stringResource(R.string.sd_export), menuAction { copyAs(preview) })
                            onRename?.let { rename -> MenuItem(stringResource(R.string.sd_rename), menuAction { rename(preview.entry) }) }
                            onDelete?.let { delete -> MenuItem(stringResource(R.string.sd_delete), menuAction { delete(preview.entry) }, danger = true) }
                    }
        }) {
            val kind = preview?.let { documentKind(it.entry.name, it.mime) }
            if (kind != null) Box(Modifier.weight(1f).fillMaxWidth()) {
                Column(Modifier.fillMaxSize()) { DocumentPreview(kind, preview.file) }
            } else if (preview != null) FilePreviewBody(text, format, render, wrap, Modifier.weight(1f).fillMaxWidth(), preview.entry.name) {
                when {
                    preview.mime.startsWith("image/") && preview.mime != "image/svg+xml" -> PreviewRaster(preview.file, preview.entry.modifiedAt)
                    else -> Text(stringResource(R.string.sd_external_preview), Modifier.padding(12.dp), style = DshType.xs13)
                }
            }
            error?.let {
                Text(it, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = DshType.xs13, color = colors.error)
                if (preview == null && !hasAllFilesAccess(context)) StoragePermissionButton(onGranted = { retry++ })
            }
            agentDestination?.let { Text(stringResource(R.string.agent_export_saved, it), Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = DshType.xs13) }
            if (!choosingAgent) agentError?.let { Text(it, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = DshType.xs13, color = colors.error) }
    }
    if (browsers.isNotEmpty()) PreviewBrowserPicker(browsers, { browsers = emptyList() }) { intent ->
        browsers = emptyList()
        operate {
            // Re-resolve through the original workspace boundary before granting the selected app access.
            val uri = repository.uriFor(sessionId, relativePath)
            intent.setDataAndType(uri, requireNotNull(browserMime))
            intent.clipData = ClipData.newRawUri(preview?.entry?.name.orEmpty(), uri)
            try { context.startActivity(intent) }
            catch (_: android.content.ActivityNotFoundException) { error = context.getString(R.string.file_preview_no_browser) }
        }
    }
    if (choosingOpening && preview != null) FileOpeningPicker(preview.entry.name) { choosingOpening = false }
    moving?.let { target ->
        DDialog({ moving = null }, stringResource(R.string.file_move), buttons = {
            DButton(stringResource(R.string.cancel), { moving = null }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.file_move), { moving = null; exportToFolder(target, move = true) }, enabled = canMove)
        }) { Text(stringResource(R.string.file_confirm_move, target.label), style = DshType.s14) }
    }
    if (choosingAgent) AgentFolderDialog(null, agentError, busy, launchAgentPicker, onDismiss = { choosingAgent = false; agentError = null })
}

@Composable
internal fun FilePreviewBody(text: WorkspaceText?, format: PreviewFormat?, render: Boolean, wrap: Boolean, modifier: Modifier, name: String,
                             fallback: @Composable () -> Unit = {}) {
    val sourceScroll = rememberScrollState()
    val wrappedScroll = rememberScrollState()
    val renderedScroll = rememberScrollState()
    val horizontalScroll = rememberScrollState()
    var htmlX by rememberSaveable { mutableStateOf(0) }
    var htmlY by rememberSaveable { mutableStateOf(0) }
    if (render && text != null && (format == PreviewFormat.Csv || format == PreviewFormat.Tsv)) {
        Box(modifier) { CsvViewer(text.text, format == PreviewFormat.Tsv) }
        return
    }
    if (render && format == PreviewFormat.Html && text != null) {
        StaticHtmlPreview(text.text, modifier.fillMaxSize(), IntOffset(htmlX, htmlY)) {
            htmlX = it.x
            htmlY = it.y
        }
        return
    }
    if (render && format == PreviewFormat.Svg && text != null) {
        SvgPreview(text.text, modifier.fillMaxSize(), zoomable = true)
        return
    }
    if (text == null) {
        Column(modifier, content = { fallback() })
        return
    }
    Column(modifier.verticalScroll(if (render) renderedScroll else if (wrap) wrappedScroll else sourceScroll)) {
        if (text?.truncated == true) Text(stringResource(R.string.sd_preview_truncated), Modifier.padding(12.dp), style = DshType.xxs12)
        when {
            render && format == PreviewFormat.Markdown && text != null -> PreviewMarkdown(text.text)
            render && format == PreviewFormat.Svg && text != null -> SvgPreview(text.text)
            text != null -> PreviewSourceText(text.text, wrap, horizontalScroll, name.substringAfterLast('.', ""))
            else -> fallback()
        }
    }
}

@Composable
internal fun FilePreviewWindow(
    name: String, hasText: Boolean, hasRender: Boolean, render: Boolean, wrap: Boolean,
    onRender: (Boolean) -> Unit, onWrap: (Boolean) -> Unit, onClose: () -> Unit,
    enabled: Boolean = true,
    menuActions: @Composable ColumnScope.(closeMenu: () -> Unit) -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    var menu by remember(name) { mutableStateOf(false) }
    var expandedReading by rememberSaveable(name) { mutableStateOf(false) }
    CapsulePreview(name, onClose, titleOverflow = TextOverflow.MiddleEllipsis, onTitle = { menu = true },
        dismissEnabled = enabled, expandedReading = expandedReading,
        actions = {
            if (hasRender) IconBtn(if (render) R.drawable.dsw_code_outline else R.drawable.dsw_browse_outline,
                { onRender(!render) }, size = 48.dp, iconSize = 21.dp, enabled = enabled,
                contentDescription = stringResource(if (render) R.string.file_preview_source else R.string.file_preview_render))
            Box {
                IconBtn(R.drawable.dsw_ellipsis_vertical_outline, { menu = true }, size = 48.dp, iconSize = 21.dp,
                    contentDescription = stringResource(R.string.more_actions), enabled = enabled)
                DMenu(menu, { menu = false }) {
                    Text(name, Modifier.widthIn(max = 280.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                        style = DshType.s14m, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    if (hasText) MenuItem(stringResource(if (wrap) R.string.file_preview_layout else R.string.file_preview_wrap), {
                        menu = false
                        onWrap(!wrap)
                    }, R.drawable.dsw_wrap_lines_outline, enabled = enabled && !render)
                    MenuItem(stringResource(if (expandedReading) R.string.capsule_collapse else R.string.capsule_expand), {
                        menu = false
                        expandedReading = !expandedReading
                    }, R.drawable.dsw_fullscreen_outline)
                    menuActions { menu = false }
                }
            }
        }, content = content)
}

internal fun workspaceExportIntent(name: String, mime: String): Intent =
    Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
        .setType(mime).putExtra(Intent.EXTRA_TITLE, name)

private suspend fun readPreview(repository: WorkspaceRepository, sessionId: String, path: String, missing: String): FilePreview {
    val file = repository.fileFor(sessionId, path)
    if (!file.isFile) throw IOException(missing)
    val mime = if (file.extension.equals("svg", ignoreCase = true)) "image/svg+xml" else WorkspaceProvider.mimeOf(file)
    val text = if (mime == "image/svg+xml" || mime.startsWith("text/") || file.extension.lowercase() in previewTextExtensions) {
        try {
            val limit = if (previewFormat(file.name, mime) == PreviewFormat.Html) 1024 * 1024 else io.github.jackwener.dsh.core.workspace.WorkspaceFiles.TEXT_LIMIT
            repository.readText(sessionId, path, limit).takeIf { it.exists }
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: IOException) { null }
    } else null
    val entry = WorkspaceFileEntry(file.name, path, false, file.length(), file.lastModified(),
        java.nio.file.Files.isSymbolicLink(file.toPath()))
    return FilePreview(entry, file, text, mime)
}

private fun fileIntent(context: Context, preview: FilePreview, uri: Uri, share: Boolean): Intent =
    workspaceFileIntent(context, preview.entry.name, preview.mime, uri, share)

internal fun workspaceFileIntent(context: Context, name: String, mime: String, uri: Uri, share: Boolean): Intent =
    Intent(if (share) Intent.ACTION_SEND else Intent.ACTION_VIEW).apply {
        if (share) {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
        } else setDataAndType(uri, mime)
        clipData = ClipData.newUri(context.contentResolver, name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

internal val previewTextExtensions = setOf("md", "markdown", "mdown", "txt", "json", "jsonl", "yaml", "yml", "toml", "csv", "tsv", "xml", "html", "htm", "svg",
    "py", "js", "ts", "tsx", "jsx", "mjs", "cjs", "kt", "java", "c", "h", "cpp", "hpp", "rs", "go", "sh", "css", "sql", "ini", "conf", "log", "gradle")
