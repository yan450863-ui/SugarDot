package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.feature.settings.CapabilitySheet
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val faces = listOf("👌", "👍", "😂", "🙏", "🤔", "🥳", "🫶", "😴")

private fun stickerBitmap(face: String, label: String): Bitmap {
    val bitmap = Bitmap.createBitmap(360, 360, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(0xfffff6e3.toInt())
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 185f }
    canvas.drawText(face, 180f, 215f, paint)
    paint.textSize = 54f
    paint.isFakeBoldText = true
    paint.color = 0xff412e29.toInt()
    if (paint.measureText(label) > 320f) paint.textSize *= 320f / paint.measureText(label)
    canvas.drawText(label, 180f, 305f, paint)
    return bitmap
}

private suspend fun saveSticker(context: Context, directory: File, uri: Uri) = withContext(Dispatchers.IO) {
    val image = loadImage(context, uri) ?: return@withContext false
    val bytes = Base64.decode(image.base64, Base64.NO_WRAP)
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    directory.mkdirs()
    val target = File(directory, "$digest.jpg")
    if (target.exists()) return@withContext true
    val temp = File.createTempFile("sticker", ".tmp", directory)
    try {
        temp.writeBytes(bytes)
        temp.renameTo(target)
    } finally {
        temp.delete()
    }
}

@Composable
internal fun StickerSheet(state: ComposerState, dismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val directory = remember { File(context.filesDir, "stickers") }
    var files by remember { mutableStateOf(emptyList<File>()) }
    var removing by remember { mutableStateOf<File?>(null) }
    var busy by remember { mutableStateOf(false) }
    suspend fun refresh() {
        files = withContext(Dispatchers.IO) {
            directory.listFiles().orEmpty().filter { it.extension == "jpg" }.sortedByDescending { it.lastModified() }
        }
    }
    LaunchedEffect(directory) { refresh() }
    fun failed() = Toast.makeText(context, R.string.file_import_failed, Toast.LENGTH_SHORT).show()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(12)) { uris ->
        scope.launch {
            busy = true
            try {
                var errors = false
                for (uri in uris.take(12)) {
                    try {
                        if (!saveSticker(context, directory, uri)) errors = true
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { errors = true }
                }
                refresh()
                if (errors) failed()
            } finally { busy = false }
        }
    }
    fun attach(bitmap: Bitmap? = null, file: File? = null) {
        if (busy) return
        if (state.images.size + state.pending >= MAX_IMAGES) {
            Toast.makeText(context, context.getString(R.string.images_limit, MAX_IMAGES), Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            busy = true
            try {
                val count = state.images.size
                if (file != null) addImages(context, state, listOf(Uri.fromFile(file)))
                else if (bitmap != null && !addBitmap(context, state, bitmap)) failed()
                if (state.images.size > count) {
                    state.focusRequest++
                    dismiss()
                }
            } finally { busy = false }
        }
    }
    val labels = stringArrayResource(R.array.sticker_labels)
    CapabilitySheet(onDismissRequest = { if (!busy) dismiss() }) { body ->
        Column(body.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.stickers), Modifier.weight(1f), style = DshType.base16m)
                TextButton(enabled = !busy, onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                    Text(stringResource(R.string.sticker_import))
                }
            }
            Text(stringResource(R.string.sticker_hint), style = DshType.xs13, color = Dsh.colors.labelSecondary)
            val tile = Modifier.aspectRatio(1f).clip(RoundedCornerShape(14.dp)).background(Dsh.colors.selector)
            LazyVerticalGrid(GridCells.Adaptive(72.dp), Modifier.weight(1f, fill = false), contentPadding = PaddingValues(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(files, key = { _, file -> file.name }) { index, file ->
                    AsyncImage(file, stringResource(R.string.sticker_item, index + 1), tile.pressable(
                        onClick = { attach(file = file) }, enabled = !busy, onLongClick = { removing = file },
                        onClickLabel = stringResource(R.string.sticker_item, index + 1)))
                }
                itemsIndexed(faces) { index, face ->
                    val label = labels[index]
                    val bitmap = remember(face, label) { stickerBitmap(face, label) }
                    Image(bitmap.asImageBitmap(), label, tile.pressable({ attach(bitmap) }, enabled = !busy, onClickLabel = label))
                }
            }
        }
    }
    removing?.let { file ->
        AlertDialog(onDismissRequest = { removing = null }, text = { Text(stringResource(R.string.sticker_remove)) },
            confirmButton = { TextButton(onClick = {
                removing = null
                scope.launch {
                    if (withContext(Dispatchers.IO) { file.delete() }) refresh() else failed()
                }
            }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.cancel)) } })
    }
}
