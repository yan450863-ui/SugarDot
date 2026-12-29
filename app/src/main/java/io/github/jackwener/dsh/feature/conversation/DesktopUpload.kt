package io.github.jackwener.dsh.feature.conversation

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.remote.*
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.serialization.json.put

private const val maxUpload = 512L * 1024 * 1024

internal suspend fun selectedUpload(resolver: ContentResolver, uri: Uri, photo: Boolean = false): DesktopUpload = withContext(Dispatchers.IO) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val image = photo || runCatching { resolver.getType(uri)?.startsWith("image/") == true }.getOrDefault(false)
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
        require(cursor.moveToFirst())
        val name = cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
            ?.takeIf { it.isNotBlank() } ?: if (image) "image" else "file"
        val col = cursor.getColumnIndex(OpenableColumns.SIZE)
        val bytes = if (col < 0 || cursor.isNull(col)) -1L else cursor.getLong(col)
        if (bytes > maxUpload) throw DesktopFailure("upload_size")
        DesktopUpload(uri.toString(), name, bytes, image = image)
    } ?: throw DesktopFailure("pick_failed")
}

internal suspend fun DesktopChat.transferFile(id: String, resolver: ContentResolver, file: DesktopUpload,
                                              progress: (Long) -> Unit): DesktopUpload = withContext(Dispatchers.IO) {
    val start = request("uploadStart", id) { put("name", file.name); put("size", file.size) }
    val token = start.uploadId ?: throw DesktopFailure("upload_failed")
    var offset = 0L
    var finished = false
    try {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(384 * 1024)
        checkNotNull(resolver.openInputStream(Uri.parse(file.uri))).use { input ->
            while (true) {
                ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                if (n == 0) continue
                if (offset + n > maxUpload) throw DesktopFailure("upload_size")
                digest.update(buffer, 0, n)
                val ack = request("uploadChunk", id) {
                    put("uploadId", token); put("offset", offset)
                    put("data", Base64.encodeToString(buffer, 0, n, Base64.NO_WRAP))
                }
                offset += n
                check(ack.accepted && ack.offset == offset)
                withContext(Dispatchers.Main) { progress(offset) }
            }
        }
        val result = request("uploadFinish", id) {
            put("uploadId", token); put("offset", offset)
            put("sha256", digest.digest().joinToString("") { "%02x".format(it) })
        }
        check(result.accepted && result.offset == offset && result.uploadId == token && !result.uploadPath.isNullOrBlank())
        finished = true
        file.copy(receipt = token, path = result.uploadPath)
    } finally {
        if (!finished) withContext(NonCancellable) {
            runCatching { withTimeout(2500) { request("uploadCancel", id) { put("uploadId", token) } } }
        }
    }
}

@Composable internal fun DesktopUploadChip(file: DesktopUpload, sent: Long?, busy: Boolean, remove: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).background(Dsh.colors.bgModule, Radius.lg).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (file.image) {
            AsyncImage(model = Uri.parse(file.uri), contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.size(36.dp).clip(Radius.md))
        } else DIcon(R.drawable.sugar_doc_outline, size = 21.dp, tint = Dsh.colors.link)
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(file.name, style = DshType.s14m, color = Dsh.colors.labelPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            val context = androidx.compose.ui.platform.LocalContext.current
            fun bytes(n: Long) = android.text.format.Formatter.formatShortFileSize(context, n)
            val label = when {
                file.path != null -> file.path
                sent != null -> bytes(sent) + if (file.size > 0) " / " + bytes(file.size) else ""
                else -> (if (file.size >= 0) bytes(file.size) + " · " else "") + stringResource(R.string.desktop_upload_target)
            }
            Text(label, style = DshType.xxs12, color = Dsh.colors.labelSecondary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        }
        IconBtn(R.drawable.dsw_close_outline, remove, enabled = !busy, size = 44.dp, iconSize = 17.dp,
            contentDescription = stringResource(R.string.remove_attachment))
    }
}
