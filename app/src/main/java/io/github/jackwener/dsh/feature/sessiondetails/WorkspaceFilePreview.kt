package io.github.jackwener.dsh.feature.sessiondetails

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.tools.hasAllFilesAccess
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.HDivider
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.copyText
import io.github.jackwener.dsh.core.designsystem.elevated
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

internal enum class PreviewFormat(val defaultRender: Boolean) { Markdown(true), Svg(true), Html(false) }

private data class FilePreview(val entry: WorkspaceFileEntry, val file: File, val text: WorkspaceText?, val mime: String) {
    val format = previewFormat(file.name, mime)
}

internal fun previewFormat(name: String, mime: String): PreviewFormat? = when {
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
    var selectedRender by rememberSaveable(sessionId, rootPath, relativePath) { mutableStateOf<Boolean?>(null) }
    var selectedWrap by rememberSaveable(sessionId, rootPath, relativePath) { mutableStateOf<Boolean?>(null) }
    var actionsExpanded by remember { mutableStateOf(false) }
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
    fun exportToFolder(destination: AgentExportDestination? = null, grant: Triple<Uri, Int, Boolean>? = null) {
        if (busy) return
        busy = true
        agentError = null
        agentDestination = null
        scope.launch {
            try {
                val binding = checkRoot()
                val target = if (grant != null) exportModel.grant(grant.first, grant.second, grant.third) else destination
                checkNotNull(target)
                agentDestination = exportModel.export.export(sessionId, relativePath, binding, expectedDestination = target)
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
        onSelected = { uri, flags, create -> exportToFolder(grant = Triple(uri, flags, create)) },
        onError = { agentError = it },
    )
    val dismiss = { if (!busy) onDismiss() }
    val preview = content
    val text = preview?.text
    val browserMime = preview?.let { previewBrowserMime(it.entry.name, it.mime) }
    val format = preview?.format?.takeIf { text?.truncated == false }
    val render = format != null && (selectedRender ?: format.defaultRender)
    val wrap = selectedWrap ?: remember(text) { text == null || !prefersFixedPreviewLayout(text.text) }
    val colors = Dsh.colors
    FilePreviewDialog(dismiss) {
            PreviewToolbar(preview?.entry?.name ?: relativePath.substringAfterLast('/'), text != null, format != null,
                render, wrap, { selectedRender = it }, { selectedWrap = it }, actions = {
                    if (preview != null) Box {
                        IconBtn(R.drawable.dsw_ellipsis_outline, { actionsExpanded = true }, size = 44.dp, iconSize = 16.dp,
                            contentDescription = stringResource(R.string.more_actions), enabled = !busy)
                        DMenu(actionsExpanded, { actionsExpanded = false }) {
                            fun menuAction(action: () -> Unit) = { actionsExpanded = false; action() }
                            if (text?.truncated == false) MenuItem(stringResource(R.string.file_preview_copy_source), menuAction { copyText(context, text.text) },
                                R.drawable.dsw_copy_outline)
                            MenuItem(stringResource(R.string.agent_export_copy), menuAction {
                                agentError = null
                                val destination = exportModel.export.destination()
                                if (destination != null) exportToFolder(destination) else choosingAgent = true
                            }, description = exportModel.export.destinationLabel())
                            MenuItem(stringResource(if (browserMime == null) R.string.sd_open else R.string.file_preview_open_browser), menuAction { operate {
                                val uri = repository.uriFor(sessionId, relativePath)
                                if (browserMime == null) context.startActivity(fileIntent(context, preview, uri, share = false))
                                else browsers = previewBrowsers(context, uri, preview.entry.name, browserMime).also {
                                    if (it.isEmpty()) error = context.getString(R.string.file_preview_no_browser)
                                }
                            } }, icon = if (browserMime == null) null else R.drawable.dsw_globe_outline)
                            MenuItem(stringResource(R.string.sd_share), menuAction { operate {
                                val uri = repository.uriFor(sessionId, relativePath)
                                context.startActivity(Intent.createChooser(fileIntent(context, preview, uri, share = true), context.getString(R.string.sd_share)))
                            } })
                            MenuItem(stringResource(R.string.sd_export), menuAction {
                                try { exporter.launch(workspaceExportIntent(preview.entry.name, preview.mime)) }
                                catch (failure: android.content.ActivityNotFoundException) { error = failure.localizedMessage ?: missing }
                            })
                            onRename?.let { rename -> MenuItem(stringResource(R.string.sd_rename), menuAction { rename(preview.entry) }) }
                            onDelete?.let { delete -> MenuItem(stringResource(R.string.sd_delete), menuAction { delete(preview.entry) }, danger = true) }
                        }
                    }
            })
            HDivider()
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (preview != null) FilePreviewBody(text, format, render, wrap, Modifier.weight(1f).fillMaxWidth()) {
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
    if (choosingAgent) AgentFolderDialog(null, agentError, busy, launchAgentPicker, onDismiss = { choosingAgent = false; agentError = null })
}

@Composable
internal fun FilePreviewBody(text: WorkspaceText?, format: PreviewFormat?, render: Boolean, wrap: Boolean, modifier: Modifier,
                             fallback: @Composable () -> Unit = {}) {
    val sourceScroll = rememberScrollState()
    val wrappedScroll = rememberScrollState()
    val renderedScroll = rememberScrollState()
    val horizontalScroll = rememberScrollState()
    var htmlX by rememberSaveable { mutableStateOf(0) }
    var htmlY by rememberSaveable { mutableStateOf(0) }
    if (render && format == PreviewFormat.Html && text != null) {
        StaticHtmlPreview(text.text, modifier.fillMaxSize(), IntOffset(htmlX, htmlY)) {
            htmlX = it.x
            htmlY = it.y
        }
        return
    }
    Column(modifier.verticalScroll(if (render) renderedScroll else if (wrap) wrappedScroll else sourceScroll)) {
        if (text?.truncated == true) Text(stringResource(R.string.sd_preview_truncated), Modifier.padding(12.dp), style = DshType.xxs12)
        when {
            render && format == PreviewFormat.Markdown && text != null -> PreviewMarkdown(text.text)
            render && format == PreviewFormat.Svg && text != null -> SvgPreview(text.text)
            text != null -> PreviewSourceText(text.text, wrap, horizontalScroll)
            else -> fallback()
        }
    }
}

@Composable
internal fun FilePreviewDialog(onClose: () -> Unit, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val colors = Dsh.colors
    val panelWidth = (LocalConfiguration.current.screenWidthDp.dp - 28.dp).coerceIn(1.dp, 420.dp)
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true, dismissOnClickOutside = true)) {
        Column(Modifier.width(panelWidth).heightIn(max = 560.dp).fillMaxHeight(0.9f)
            .elevated(Radius.panel, colors.borderL4, 12.dp).clip(Radius.panel).background(colors.bgLayer2), content = content)
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun PreviewToolbar(name: String, hasText: Boolean, hasRender: Boolean, render: Boolean, wrap: Boolean,
                            onRender: (Boolean) -> Unit, onWrap: (Boolean) -> Unit, actions: (@Composable () -> Unit)? = null) {
    val colors = Dsh.colors
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 10.dp, end = if (actions == null) 10.dp else 3.dp)) {
        val wrapModes = listOf(stringResource(R.string.file_preview_layout), stringResource(R.string.file_preview_wrap))
        val displayModes = if (hasRender) listOf(stringResource(R.string.file_preview_source), stringResource(R.string.file_preview_render)) else emptyList()
        val textMeasure = rememberTextMeasurer()
        val density = LocalDensity.current
        val labelStyle = DshType.xxxs11.copy(fontWeight = FontWeight.Bold)
        val switchWidth = (displayModes + wrapModes).fold(0.dp) { acc, label ->
            val width = with(density) { textMeasure.measure(label, labelStyle, maxLines = 1).size.width.toDp() }
            acc + (width + 10.dp).coerceAtLeast(36.dp)
        } + if (hasRender) 5.dp else 0.dp
        val toolbarReserve = 28.dp + 5.dp + if (actions == null) 0.dp else 49.dp
        val controlsFit = switchWidth + toolbarReserve <= maxWidth
        val controls: @Composable () -> Unit = {
            if (hasRender) PreviewSwitch(R.string.file_preview_source, R.string.file_preview_render, render, onSelected = onRender)
            PreviewSwitch(R.string.file_preview_layout, R.string.file_preview_wrap, wrap, enabled = !render, onSelected = onWrap)
        }
        Column {
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(name, Modifier.weight(1f), style = DshType.xxs12m, color = colors.labelPrimary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (hasText && controlsFit) controls()
                actions?.invoke()
            }
            if (hasText && !controlsFit) FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                controls()
            }
        }
    }
}

@Composable
private fun PreviewSwitch(first: Int, second: Int, secondSelected: Boolean, enabled: Boolean = true, onSelected: (Boolean) -> Unit) {
    val colors = Dsh.colors
    Box {
        Box(Modifier.matchParentSize().padding(vertical = 8.dp).clip(CircleShape).background(colors.bgLayer3))
        Row(Modifier.selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
            for ((choice, res) in listOf(false to first, true to second)) {
                val selected = choice == secondSelected
                val label = stringResource(res)
                val plain = DshType.xxxs11
                val bold = plain.copy(fontWeight = FontWeight.Bold)
                Box(Modifier.widthIn(min = 36.dp).height(44.dp).clip(CircleShape)
                    .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = { onSelected(choice) })
                    .padding(horizontal = 5.dp, vertical = 3.dp), contentAlignment = Alignment.Center) {
                    // Reserve the bold label width so changing the selection cannot move either capsule.
                    Text(label, Modifier.alpha(0f).clearAndSetSemantics {}, style = bold, maxLines = 1)
                    val color = when {
                        !enabled -> colors.labelSecondary.copy(alpha = 0.62f)
                        selected -> colors.success
                        else -> colors.labelSecondary
                    }
                    Text(label, color = color, style = if (selected && enabled) bold else plain, maxLines = 1)
                }
            }
        }
    }
}

internal fun workspaceExportIntent(name: String, mime: String): Intent =
    Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
        .setType(mime).putExtra(Intent.EXTRA_TITLE, name)

private suspend fun readPreview(repository: WorkspaceRepository, sessionId: String, path: String, missing: String): FilePreview {
    val file = repository.fileFor(sessionId, path)
    if (!file.isFile) throw IOException(missing)
    val mime = if (file.extension.equals("svg", ignoreCase = true)) "image/svg+xml" else WorkspaceProvider.mimeOf(file)
    val text = if (mime == "image/svg+xml" || mime.startsWith("text/") || file.extension.lowercase() in previewTextExtensions) {
        try { repository.readText(sessionId, path).takeIf { it.exists } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: IOException) { null }
    } else null
    val entry = WorkspaceFileEntry(file.name, path, false, file.length(), file.lastModified(),
        java.nio.file.Files.isSymbolicLink(file.toPath()))
    return FilePreview(entry, file, text, mime)
}

private fun fileIntent(context: Context, preview: FilePreview, uri: Uri, share: Boolean): Intent =
    Intent(if (share) Intent.ACTION_SEND else Intent.ACTION_VIEW).apply {
        if (share) {
            type = preview.mime
            putExtra(Intent.EXTRA_STREAM, uri)
        } else setDataAndType(uri, preview.mime)
        clipData = ClipData.newUri(context.contentResolver, preview.entry.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

internal val previewTextExtensions = setOf("md", "markdown", "mdown", "txt", "json", "jsonl", "yaml", "yml", "toml", "csv", "xml", "html", "htm", "svg",
    "py", "js", "ts", "tsx", "jsx", "mjs", "cjs", "kt", "java", "c", "h", "cpp", "hpp", "rs", "go", "sh", "css", "sql", "ini", "conf", "log", "gradle")
