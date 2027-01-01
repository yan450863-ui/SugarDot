package io.github.jackwener.dsh.feature.conversation

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import io.github.jackwener.dsh.R
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val CAPTURE_PREFIX = "sugar-photo-"
private const val CAPTURE_MAX_AGE_MS = 24 * 60 * 60 * 1000L

@Composable
internal fun rememberSugarPhotoCapture(
    draft: ComposerState,
    isChatVisible: Boolean,
    activeSessionId: () -> String?,
): () -> Unit {
    val context = LocalContext.current
    val chatVisible by rememberUpdatedState(isChatVisible)
    var cameraFile by rememberSaveable { mutableStateOf<String?>(null) }
    var cameraOwner by rememberSaveable { mutableStateOf<String?>(null) }
    var cameraFinished by rememberSaveable { mutableStateOf(false) }
    var photo by remember(draft, isChatVisible) { mutableStateOf<Bitmap?>(null) }

    fun isCurrentDraft() = chatVisible && draft.sessionId == activeSessionId()

    fun discardCapture() {
        cameraFile?.let { File(context.cacheDir, it).delete() }
        cameraFile = null
        cameraOwner = null
        cameraFinished = false
    }

    fun showImageLimit() {
        Toast.makeText(context, context.getString(R.string.images_limit, MAX_IMAGES), Toast.LENGTH_SHORT).show()
    }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        if (saved && cameraFile != null && cameraOwner == draft.sessionId && isCurrentDraft()) cameraFinished = true
        else discardCapture()
    }

    LaunchedEffect(cameraFinished, cameraFile, draft, isChatVisible) {
        val name = cameraFile ?: return@LaunchedEffect
        if (cameraOwner != draft.sessionId || !isCurrentDraft()) {
            // An in-flight camera still owns the file. Ignore its result before allowing another launch.
            if (cameraFinished) discardCapture() else cameraOwner = null
            return@LaunchedEffect
        }
        if (!cameraFinished) return@LaunchedEffect
        val decoded = withContext(Dispatchers.IO) {
            runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(File(context.cacheDir, name))) { decoder, info, _ ->
                    val width = info.size.width
                    val height = info.size.height
                    val scale = (COMPOSER_IMAGE_MAX_EDGE.toFloat() / maxOf(width, height)).coerceAtMost(1f)
                    decoder.setTargetSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                }
            }.getOrNull()
        }
        discardCapture()
        if (!isCurrentDraft()) return@LaunchedEffect
        if (decoded != null) photo = decoded
        else Toast.makeText(context, R.string.sugar_photo_read_failed, Toast.LENGTH_SHORT).show()
    }

    photo?.let { source ->
        SugarPhotoEditor(
            source = source,
            onCancel = { photo = null },
            onAttach = attach@{ rendered ->
                val canAttach = { isCurrentDraft() && photo === source }
                if (!canAttach()) return@attach
                if (draft.images.size + draft.pending >= MAX_IMAGES) {
                    showImageLimit()
                } else if (addBitmap(context, draft, rendered, canAttach = canAttach)) {
                    photo = null
                } else if (canAttach()) {
                    Toast.makeText(context, R.string.sugar_photo_save_failed, Toast.LENGTH_SHORT).show()
                }
            },
        )
    }

    return {
        if (isCurrentDraft() && cameraFile == null && photo == null) {
            if (draft.images.size + draft.pending >= MAX_IMAGES) {
                showImageLimit()
            } else {
                runCatching {
                    // Recover private files left by an interrupted camera session.
                    val cutoff = System.currentTimeMillis() - CAPTURE_MAX_AGE_MS
                    context.cacheDir.listFiles { file ->
                        file.name.startsWith(CAPTURE_PREFIX) && file.name.endsWith(".jpg") && file.lastModified() < cutoff
                    }?.forEach { it.delete() }
                    val file = File.createTempFile(CAPTURE_PREFIX, ".jpg", context.cacheDir)
                    cameraFile = file.name
                    cameraOwner = draft.sessionId
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                    camera.launch(uri)
                }.onFailure {
                    discardCapture()
                    Toast.makeText(context, R.string.sugar_camera_unavailable, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
