package io.github.jackwener.dsh.feature.conversation

import android.text.format.Formatter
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
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.painter.Painter
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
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
import io.github.jackwener.dsh.core.session.Turn
import io.github.jackwener.dsh.core.session.WORKDIR_CHANGE
import io.github.jackwener.dsh.core.workspace.WorkspaceFiles
import io.github.jackwener.dsh.core.workspace.WorkspaceChangeSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal class WorkspaceArtifacts(
    val sessionId: String,
    val rootPath: String,
    private val changesByTurn: Map<Long, WorkspaceChangeSet>,
    val open: (String) -> Unit,
) {
    val root = File(rootPath)

    fun changes(endedAt: Long?): WorkspaceChangeSet? = endedAt?.let(changesByTurn::get)

    fun changedFiles(endedAt: Long?): List<String> = changes(endedAt)?.changes.orEmpty()
        .filter { it.kind == "added" || it.kind == "modified" }.map { it.relativePath }

    fun resolveLink(link: String, changedFiles: List<String>, workingDirectory: String?): String? =
        WorkspaceArtifactPaths.resolveLink(root, link, changedFiles, workingDirectory)
}

/** Preserve the working directory at each reply, even after later turns change it. */
internal fun artifactDirectoriesByTurn(turns: List<Turn>): Map<String, String> = buildMap {
    var current: String? = null
    for (turn in turns) {
        turn.blocks.asSequence().filterIsInstance<Block.Notice>()
            .lastOrNull { it.kind == WORKDIR_CHANGE }?.let { current = it.text }
        current?.let { put(turn.key, it) }
    }
}

@Composable
internal fun WorkspaceReplyLinks(artifacts: WorkspaceArtifacts, endedAt: Long?, workingDirectory: String?, content: @Composable () -> Unit) {
    val previous = LocalUriHandler.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val images = remember(artifacts, endedAt, workingDirectory) { WorkspaceImageTransformer(artifacts, endedAt, workingDirectory) }
    CompositionLocalProvider(LocalDshMarkdownImages provides images, LocalUriHandler provides object : UriHandler {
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
        val file by key(artifacts.sessionId, artifacts.rootPath, endedAt, workingDirectory, link) {
            produceState<File?>(null) {
                value = withContext(Dispatchers.IO) {
                    artifacts.resolveLink(link, artifacts.changedFiles(endedAt), workingDirectory)?.let { path ->
                        runCatching { WorkspaceFiles.resolve(artifacts.root, path) }.getOrNull()
                    }
                }
            }
        }
        val source = file ?: return null
        val context = LocalContext.current
        val request = remember(source, context) { ImageRequest.Builder(context).data(source).size(2048, 2048).build() }
        val painter = rememberAsyncImagePainter(request)
        val handler = LocalUriHandler.current
        return ImageData(painter, modifier = Modifier.clickable { handler.openUri(link) }, contentDescription = link)
    }

    @Composable
    override fun intrinsicSize(painter: Painter): Size {
        val state = (painter as? AsyncImagePainter)?.state?.collectAsState()?.value
        return state?.painter?.intrinsicSize ?: painter.intrinsicSize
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
    val files by key(artifacts.sessionId, artifacts.rootPath, endedAt, changedFiles, replies, workingDirectory, downloads) {
        produceState(emptyList<TurnFile>()) {
            value = withContext(Dispatchers.IO) {
                val shared = WorkspaceArtifactPaths.sharedFiles(artifacts.root, replies.map { it.text }, changedFiles, workingDirectory)
                (downloads + shared).distinct().mapNotNull { path ->
                    val file = runCatching { WorkspaceFiles.resolve(artifacts.root, path) }.getOrNull()
                    file?.takeIf { it.isFile && it.canRead() }?.let { TurnFile(path, it.length()) }
                }
            }
        }
    }
    return files
}

@Composable
internal fun TurnFileList(files: List<TurnFile>, onOpen: (String) -> Unit) {
    if (files.isEmpty()) return
    var showAll by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.sd_turn_files)
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.sd_turn_files), Modifier.padding(bottom = 2.dp),
            style = DshType.xxs12, color = Dsh.colors.labelSecondary)
        for (file in files.take(INLINE_FILE_COUNT)) key(file.path) {
            TurnFileRow(file) { onOpen(file.path) }
        }
        if (files.size > INLINE_FILE_COUNT) {
            DButton(stringResource(R.string.sd_show_all), { showAll = true },
                size = BtnSize.Sm, variant = BtnVariant.Ghost)
        }
    }
    if (showAll) {
        DDialog(onDismiss = { showAll = false }, title = title, buttons = {
            DButton(stringResource(R.string.sd_close), { showAll = false }, variant = BtnVariant.Outline)
        }) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(files, key = { it.path }) { file ->
                    TurnFileRow(file) {
                        showAll = false
                        onOpen(file.path)
                    }
                }
            }
        }
    }
}

private const val INLINE_FILE_COUNT = 3

internal data class TurnFile(val path: String, val bytes: Long)

@Composable
private fun TurnFileRow(file: TurnFile, onOpen: () -> Unit) {
    val context = LocalContext.current
    val colors = Dsh.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.lg).background(colors.bgModule)
        .clickable(onClick = onOpen).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        DIcon(R.drawable.dsw_inspect_outline, size = 18.dp, tint = colors.link)
        Column(Modifier.weight(1f)) {
            Text(file.path.substringAfterLast('/'), style = DshType.xs13m, color = colors.link,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${file.path} · ${Formatter.formatShortFileSize(context, file.bytes)}", style = DshType.xxs12,
                color = colors.labelTertiary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = colors.labelTertiary)
    }
}
