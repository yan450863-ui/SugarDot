package io.github.jackwener.dsh.feature.conversation

import android.content.Intent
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
internal fun TurnFileList(files: List<TurnFile>, artifacts: WorkspaceArtifacts) {
    if (files.isEmpty()) return
    var showAll by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.sd_turn_files) + " · ${files.size}"
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, Modifier.padding(bottom = 2.dp),
            style = DshType.xxs12, color = Dsh.colors.labelSecondary)
        for (file in files.take(INLINE_FILE_COUNT)) key(file.path) {
            TurnFileRow(file, artifacts) { artifacts.open(file.path) }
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
                    TurnFileRow(file, artifacts) {
                        showAll = false
                        artifacts.open(file.path)
                    }
                }
            }
        }
    }
}

private const val INLINE_FILE_COUNT = 3

internal data class TurnFile(val path: String, val bytes: Long)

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
private fun TurnFileRow(file: TurnFile, artifacts: WorkspaceArtifacts, onOpen: () -> Unit) {
    val context = LocalContext.current
    val colors = Dsh.colors
    val scope = rememberCoroutineScope()
    val name = file.path.substringAfterLast('/')
    val ext = name.substringAfterLast('.', "").uppercase().takeIf { it.length in 1..10 } ?: "文件"
    var menu by remember(artifacts.rootPath, file.path) { mutableStateOf(false) }
    fun send(share: Boolean) {
        menu = false
        scope.launch {
            try {
                val intent = withContext(Dispatchers.IO) {
                    val target = WorkspaceFiles.resolve(artifacts.root, file.path)
                    require(target.isFile && target.canRead())
                    val uri = WorkspaceFiles.uriFor(context, artifacts.root, file.path)
                    workspaceFileIntent(context, name, WorkspaceProvider.mimeOf(target), uri, share)
                }
                context.startActivity(if (share) Intent.createChooser(intent, context.getString(R.string.sd_share)) else intent)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: android.content.ActivityNotFoundException) {
                Toast.makeText(context, "没有找到可以打开此文件的应用", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                Toast.makeText(context, R.string.sd_file_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).clip(Radius.lg).background(colors.bgModule)
        .pressable(onOpen, Radius.lg, onClickLabel = "预览文件").padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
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
        Box {
            IconBtn(R.drawable.dsw_ellipsis_outline, { menu = true }, contentDescription = "文件操作 · $name")
            DMenu(menu, { menu = false }) {
                MenuItem("预览", { menu = false; onOpen() }, R.drawable.dsw_inspect_outline)
                MenuItem("用其他应用打开", { send(false) }, R.drawable.dsw_folder_open_outline)
                MenuItem(stringResource(R.string.sd_share), { send(true) }, R.drawable.dsw_share_outline)
                MenuItem("复制路径", { menu = false; copyText(context, file.path) }, R.drawable.dsw_copy_outline,
                    description = file.path)
            }
        }
    }
}
