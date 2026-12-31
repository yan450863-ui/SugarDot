package io.github.jackwener.dsh.feature.sessiondetails

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.copyText
import io.github.jackwener.dsh.core.designsystem.DshTheme
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.CapsuleMenuItem as MenuItem
import io.github.jackwener.dsh.core.platform.WorkspaceProvider
import io.github.jackwener.dsh.core.workspace.WorkspaceFiles
import io.github.jackwener.dsh.core.workspace.WorkspaceText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

internal data class ReadOnlyDocument(val name: String, val mime: String, val text: WorkspaceText?, val file: File? = null,
    val stream: (() -> InputStream?)? = null)

@Composable
internal fun ReadOnlyFilePreview(name: String, identity: Any, onClose: () -> Unit, browserUri: (suspend () -> Uri)? = null,
                                 menuActions: @Composable (closeMenu: () -> Unit) -> Unit = {},
                                 load: suspend () -> ReadOnlyDocument) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val result by produceState<Result<ReadOnlyDocument>?>(null, identity) {
        value = null
        value = try { Result.success(withContext(Dispatchers.IO) { load() }) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { Result.failure(failure) }
    }
    val document = result?.getOrNull()
    val text = document?.text
    val format = document?.let { previewFormat(it.name, it.mime) }?.takeIf { text?.truncated == false }
    var renderChoice by rememberSaveable(identity) { mutableStateOf<Boolean?>(null) }
    var wrapChoice by rememberSaveable(identity) { mutableStateOf<Boolean?>(null) }
    var browsers by remember(identity) { mutableStateOf<List<PreviewBrowser>>(emptyList()) }
    var browserError by remember(identity) { mutableStateOf(false) }
    val browserMime = document?.let { previewBrowserMime(it.name, it.mime) }
    val render = format != null && (renderChoice ?: format.defaultRender)
    val wrap = wrapChoice ?: remember(text) { text == null || !prefersFixedPreviewLayout(text.text) }
    val colors = Dsh.colors
    if (result == null) return
    if (document != null && !canPreviewFile(document.name, document.mime, text != null)) {
        FileActionCard(document.name, document.file?.length(), document.file, false, onClose,
            if (browserUri == null || document.file == null) null else ({
                scope.launch {
                    try {
                        val uri = browserUri()
                        if (document.name.endsWith(".apk", true)) context.installPackageFile(document.name, uri)
                        else context.openOtherApp(document.name, document.mime, uri)
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { browserError = true }
                }
            })) {
            menuActions { }
            if (browserError) Text(stringResource(R.string.file_no_app), style = DshType.xs13, color = colors.error)
        }
        return
    }
    FilePreviewWindow(document?.name ?: name, text != null, format != null, render, wrap,
        { renderChoice = it }, { wrapChoice = it }, onClose, menuActions = { closeMenu ->
                menuActions(closeMenu)
                if (text?.truncated == false) MenuItem(stringResource(R.string.file_preview_copy_source), {
                    closeMenu()
                    copyText(context, text.text)
                }, R.drawable.dsw_copy_outline)
                if (browserUri != null && document != null && browserMime != null) {
                        MenuItem(stringResource(R.string.file_preview_open_browser), {
                            closeMenu()
                            scope.launch {
                                browserError = false
                                try {
                                    browsers = previewBrowsers(context, browserUri(), document.name, browserMime)
                                    browserError = browsers.isEmpty()
                                } catch (cancelled: CancellationException) { throw cancelled }
                                catch (_: Exception) { browserError = true }
                            }
                        }, R.drawable.dsw_globe_outline)
                }
        }) {
        val kind = document?.takeIf { text == null }?.let { documentKind(it.name, it.mime) }
        if (kind != null) Column(Modifier.weight(1f).fillMaxWidth()) {
            DocumentPreview(kind, document.file, document.stream)
        } else FilePreviewBody(text, format, render, wrap, Modifier.weight(1f).fillMaxWidth(), document?.name.orEmpty()) {
            when {
                result?.isFailure == true -> Text(stringResource(R.string.sd_file_unavailable), Modifier.padding(12.dp), style = DshType.xs13, color = colors.error)
                document?.file != null && document.mime.startsWith("image/") -> PreviewRaster(document.file, document.file.lastModified())
                document != null -> Text(stringResource(R.string.sd_external_preview), Modifier.padding(12.dp), style = DshType.xs13)
            }
        }
        if (browserError) Text(stringResource(R.string.file_preview_no_browser), Modifier.padding(12.dp), style = DshType.xs13, color = colors.error)
    }
    if (browsers.isNotEmpty()) PreviewBrowserPicker(browsers, { browsers = emptyList() }) { intent ->
        browsers = emptyList()
        try { context.startActivity(intent) }
        catch (_: android.content.ActivityNotFoundException) { browserError = true }
        catch (_: SecurityException) { browserError = true }
    }
}

internal fun projectPreview(file: File): ReadOnlyDocument {
    check(file.isFile)
    val mime = WorkspaceProvider.mimeOf(file)
    val text = if (acceptsText(file.name, mime)) readTextPreview { file.inputStream() } else null
    return ReadOnlyDocument(file.name, mime, text, file)
}

private fun acceptsText(name: String, mime: String) = mime.startsWith("text/") || previewFormat(name, mime) != null ||
    mime in setOf("application/json", "application/xml") || name.substringAfterLast('.', "").lowercase() in previewTextExtensions

private fun readTextPreview(open: () -> InputStream?): WorkspaceText? {
    val limit = WorkspaceFiles.TEXT_LIMIT
    val bytes = open()?.use { WorkspaceFiles.readLimited(it, limit + 1) } ?: error("Document stream unavailable")
    if (bytes.any { it == 0.toByte() }) return null
    return WorkspaceText(String(bytes, 0, minOf(bytes.size, limit), Charsets.UTF_8), null, true, bytes.size > limit)
}

class FilePreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data?.takeIf { intent.action == Intent.ACTION_VIEW && it.scheme == ContentResolver.SCHEME_CONTENT }
        if (uri == null) { finish(); return }
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        val requestedMime = intent.type.orEmpty()
        setContent {
            DshTheme {
                ReadOnlyFilePreview(stringResource(R.string.file_preview_open_label), uri, ::finish, browserUri = { uri }) {
                    contentPreview(contentResolver, uri, requestedMime)
                }
            }
        }
    }
}

private fun contentPreview(resolver: ContentResolver, uri: Uri, requestedMime: String): ReadOnlyDocument {
    // Only open the URI already granted by the caller. Display names never become filesystem paths.
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    } ?: "Document"
    val mime = resolver.getType(uri)?.takeUnless { it == "application/octet-stream" } ?: requestedMime
    val text = if (acceptsText(name, mime)) readTextPreview { resolver.openInputStream(uri) } else null
    return ReadOnlyDocument(name, mime, text, stream = { resolver.openInputStream(uri) })
}
