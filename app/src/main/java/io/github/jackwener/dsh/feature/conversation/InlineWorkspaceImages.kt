package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.ToolState
import io.github.jackwener.dsh.core.session.Turn
import io.github.jackwener.dsh.core.workspace.WorkspaceFiles
import io.github.jackwener.dsh.feature.sessiondetails.renderSvgPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun InlineWorkspaceImages(turn: Turn, artifacts: WorkspaceArtifacts?, workingDirectory: String?) {
    if (artifacts == null) return
    val replies = remember(turn.blocks) { finalReplyBlocks(turn).map { it.text } }
    val generated = remember(turn.blocks) {
        turn.blocks.filterIsInstance<Block.Tool>().filter { it.name == "generate_image" && it.state == ToolState.Done }
            .mapNotNull { it.result }
    }
    val changedFiles = artifacts.changedFiles(turn.endTime)
    val paths by key(artifacts.sessionId, artifacts.rootPath, replies, generated, changedFiles, workingDirectory) {
        produceState(emptyList<String>()) {
            value = withContext(Dispatchers.IO) {
                workspaceInlineImagePaths(artifacts.root, replies, generated, changedFiles, workingDirectory)
            }
        }
    }
    if (paths.isEmpty()) return
    var selected by remember(artifacts.sessionId, paths) { mutableStateOf<Int?>(null) }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        val tileWidth = when (paths.size) { 1 -> maxWidth; 2 -> (maxWidth - 6.dp) / 2; else -> maxWidth * .45f }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(paths.size) { index ->
                val path = paths[index]
                val painter = workspaceImagePainter(artifacts, path)
                val tile = Modifier.width(tileWidth).then(if (paths.size > 1) Modifier.aspectRatio(1f) else Modifier.heightIn(max = 380.dp))
                    .clip(Radius.lg).clickable { selected = index }
                if (painter != null) Image(painter, path.substringAfterLast('/'), tile,
                    contentScale = if (paths.size > 1) ContentScale.Crop else ContentScale.Fit)
                else Box(tile.height(72.dp))
            }
        }
    }
    selected?.let { index -> ImageGallery(paths.size, index, { i -> workspacePreviewBitmap(artifacts, paths[i]) },
        { selected = null }, openFile = { i -> selected = null; artifacts.open(paths[i]) }) }
}

/** This loader accepts checked workspace paths only and does not use a network fetcher. */
@Composable
internal fun workspaceImagePainter(artifacts: WorkspaceArtifacts, path: String): Painter? {
    val context = LocalContext.current
    if (path.endsWith(".svg", ignoreCase = true)) {
        val image by key(artifacts.sessionId, artifacts.rootPath, path) {
            produceState<ImageBitmap?>(null, artifacts, path) {
                value = null
                value = try {
                    val svg = withContext(Dispatchers.IO) {
                        WorkspaceFiles.readText(artifacts.root, path).takeIf { it.exists && !it.truncated }?.text
                    }
                    if (svg == null) null else withContext(Dispatchers.Default) { renderSvgPreview(svg).asImageBitmap() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } catch (_: StackOverflowError) {
                    null
                }
            }
        }
        return image?.let { remember(it) { BitmapPainter(it) } }
    }
    val file by key(artifacts.sessionId, artifacts.rootPath, path) {
        produceState<File?>(null, artifacts, path) {
            value = null
            value = withContext(Dispatchers.IO) {
                runCatching { WorkspaceFiles.resolve(artifacts.root, path) }.getOrNull()
                    ?.takeIf { it.isFile && it.canRead() && it.length() in 1..(24L * 1024 * 1024) }
            }
        }
    }
    val source = file ?: return null
    val request = remember(source, artifacts, context) { ImageRequest.Builder(context).data(source).size(1280, 1280).build() }
    val state by rememberAsyncImagePainter(request).state.collectAsState()
    return (state as? AsyncImagePainter.State.Success)?.painter
}
