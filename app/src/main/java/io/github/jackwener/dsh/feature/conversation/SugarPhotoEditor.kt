package io.github.jackwener.dsh.feature.conversation

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import io.github.jackwener.dsh.core.designsystem.DSlider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.jackwener.dsh.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun SugarPhotoEditor(
    source: Bitmap,
    onCancel: () -> Unit,
    onAttach: suspend (Bitmap) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val full = remember(source) { IntRect(0, 0, source.width, source.height) }
    val edits = remember(source) { mutableStateListOf<PhotoEdit>() }
    var tool by remember(source) { mutableStateOf(PhotoTool.Crop) }
    var crop by remember(source) { mutableStateOf(full) }
    var activeStroke by remember(source) { mutableStateOf<PhotoStroke?>(null) }
    var gestureActive by remember(source) { mutableStateOf(false) }
    var strokeVersion by remember(source) { mutableIntStateOf(0) }
    var textAnchor by remember(source) { mutableStateOf<Offset?>(null) }
    var selectedCaption by remember(source) { mutableIntStateOf(-1) }
    var busy by remember(source) { mutableStateOf(false) }
    var penSize by remember(source) { mutableStateOf(.28f) }
    var mosaicSize by remember(source) { mutableStateOf(.35f) }
    var textSize by remember(source) { mutableStateOf(.4f) }

    val appliedCrop = edits.lastOrNull { it is PhotoEdit.Crop }?.let { (it as PhotoEdit.Crop).bounds } ?: full
    val visibleRegion = if (tool == PhotoTool.Crop) full else appliedCrop
    val shortSide = minOf(appliedCrop.width, appliedCrop.height).toFloat()
    val penPixels = (shortSide * (.003f + penSize * .04f)).coerceAtLeast(1f)
    val mosaicPixels = (shortSide * (.008f + mosaicSize * .07f)).roundToInt().coerceAtLeast(2)
    val minCaptionPixels = (shortSide * .027f).coerceAtLeast(3f)
    val maxCaptionPixels = (shortSide * .137f).coerceAtLeast(minCaptionPixels + 1f)
    fun captionPixels(value: Float) = minCaptionPixels + value * (maxCaptionPixels - minCaptionPixels)
    val selectedText = edits.getOrNull(selectedCaption) as? PhotoCaption
    val canEdit = !busy && !gestureActive

    fun applyCrop() {
        if (crop != appliedCrop) edits.add(PhotoEdit.Crop(crop))
    }

    fun save() {
        if (busy || gestureActive) return
        busy = true
        val outputCrop = if (tool == PhotoTool.Crop) crop else appliedCrop
        val operations = edits.toList()
        scope.launch {
            try {
                val output = withContext(Dispatchers.Default) {
                    runCatching { renderPhoto(source, outputCrop, operations) }.getOrNull()
                }
                if (output != null) onAttach(output)
                else Toast.makeText(context, R.string.sugar_photo_save_failed, Toast.LENGTH_SHORT).show()
            } finally {
                busy = false
            }
        }
    }

    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Column(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onCancel) { Text(stringResource(R.string.sugar_photo_cancel)) }
                Text(
                    stringResource(R.string.sugar_photo_title),
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium,
                )
                IconButton(
                    onClick = {
                        if (tool == PhotoTool.Crop && crop != appliedCrop) {
                            crop = appliedCrop
                        } else if (edits.isNotEmpty()) {
                            val removed = edits.removeAt(edits.lastIndex)
                            if (removed is PhotoEdit.Crop) {
                                crop = (edits.lastOrNull { it is PhotoEdit.Crop } as? PhotoEdit.Crop)?.bounds ?: full
                            }
                            selectedCaption = -1
                        }
                    },
                    enabled = canEdit && (edits.isNotEmpty() || crop != appliedCrop),
                ) { Icon(PhotoUndoIcon, stringResource(R.string.sugar_photo_undo)) }
                Button(onClick = { save() }, enabled = canEdit) {
                    Text(stringResource(if (busy) R.string.sugar_photo_saving else R.string.sugar_photo_done))
                }
            }

            Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF1A1B20)).padding(16.dp)) {
                val canvasLabel = stringResource(R.string.sugar_photo_canvas)
                Canvas(
                    Modifier.fillMaxSize().semantics { contentDescription = canvasLabel }
                        .pointerInput(tool, visibleRegion, penPixels, mosaicPixels, busy) {
                            if (busy) return@pointerInput
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                if (size.width <= 0 || size.height <= 0) return@awaitEachGesture
                                val viewport = PhotoViewport.fit(size.width.toFloat(), size.height.toFloat(), visibleRegion)
                                val start = viewport.image(down.position)
                                val originalCrop = crop
                                val cropDrag = if (tool == PhotoTool.Crop) {
                                    CropDrag.start(start, crop, full, 22.dp.toPx() / viewport.scale,
                                        (32.dp.toPx() / viewport.scale).roundToInt().coerceAtLeast(1))
                                } else null
                                if (cropDrag == null && !viewport.contains(start)) return@awaitEachGesture
                                if (tool == PhotoTool.Crop && cropDrag == null) return@awaitEachGesture
                                val stroke = when (tool) {
                                    PhotoTool.Draw -> PhotoInk(start, penPixels)
                                    PhotoTool.Mosaic -> PhotoMosaic(source, start, mosaicPixels)
                                    else -> null
                                }
                                gestureActive = true
                                activeStroke = stroke
                                down.consume()
                                var didRelease = false
                                var isTap = true
                                try {
                                    while (true) {
                                        val changes = awaitPointerEvent().changes
                                        if (changes.any { it.id != down.id && it.pressed }) break
                                        val change = changes.firstOrNull { it.id == down.id } ?: break
                                        if (change.isConsumed) break
                                        if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) isTap = false
                                        val point = viewport.image(change.position)
                                        if (change.position != change.previousPosition) {
                                            cropDrag?.let { crop = it.move(point) }
                                            if (stroke != null) {
                                                stroke.extend(viewport.bound(point))
                                                strokeVersion++
                                            }
                                        }
                                        change.consume()
                                        if (!change.pressed) {
                                            didRelease = true
                                            if (stroke != null) edits.add(stroke)
                                            if (tool == PhotoTool.Text && isTap) {
                                                selectedCaption = edits.indexOfLast { it is PhotoCaption && it.contains(start) }
                                                if (selectedCaption < 0) textAnchor = start
                                            }
                                            break
                                        }
                                    }
                                } finally {
                                    activeStroke = null
                                    if (cropDrag != null && !didRelease) crop = originalCrop
                                    gestureActive = false
                                }
                            }
                        },
                ) {
                    if (size.width <= 0f || size.height <= 0f) return@Canvas
                    val viewport = PhotoViewport.fit(size.width, size.height, visibleRegion)
                    val topLeft = viewport.origin
                    val right = topLeft.x + visibleRegion.width * viewport.scale
                    val bottom = topLeft.y + visibleRegion.height * viewport.scale
                    // Read the stroke version in the draw phase because stroke paths mutate in place.
                    val stroke = activeStroke?.also { strokeVersion }
                    clipRect(topLeft.x, topLeft.y, right, bottom) {
                        drawIntoCanvas { composeCanvas ->
                            val canvas = composeCanvas.nativeCanvas
                            val count = canvas.save()
                            canvas.translate(topLeft.x, topLeft.y)
                            canvas.scale(viewport.scale, viewport.scale)
                            canvas.translate(-visibleRegion.left.toFloat(), -visibleRegion.top.toFloat())
                            drawPhoto(canvas, source, edits, stroke)
                            canvas.restoreToCount(count)
                        }
                        if (tool == PhotoTool.Text && selectedText != null) {
                            val (start, end) = selectedText.let {
                                viewport.view(it.topLeft) to viewport.view(it.bottomRight)
                            }
                            drawRect(Color.White, start, Size(end.x - start.x, end.y - start.y), style = Stroke(1.dp.toPx()))
                        }
                    }
                    if (tool == PhotoTool.Crop) {
                        val start = viewport.view(Offset(crop.left.toFloat(), crop.top.toFloat()))
                        val end = viewport.view(Offset(crop.right.toFloat(), crop.bottom.toFloat()))
                        val shade = Color.Black.copy(alpha = .55f)
                        fun shadeRect(left: Float, top: Float, rightEdge: Float, bottomEdge: Float) {
                            if (rightEdge > left && bottomEdge > top) {
                                drawRect(shade, Offset(left, top), Size(rightEdge - left, bottomEdge - top))
                            }
                        }
                        shadeRect(topLeft.x, topLeft.y, right, start.y)
                        shadeRect(topLeft.x, end.y, right, bottom)
                        shadeRect(topLeft.x, start.y, start.x, end.y)
                        shadeRect(end.x, start.y, right, end.y)
                        drawRect(Color.White, start, Size(end.x - start.x, end.y - start.y), style = Stroke(1.5.dp.toPx()))
                        for (corner in listOf(start, Offset(end.x, start.y), Offset(start.x, end.y), end)) {
                            drawCircle(Color.Black, 5.dp.toPx(), corner)
                            drawCircle(Color.White, 4.dp.toPx(), corner)
                        }
                    }
                }
            }

            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    for (option in PhotoTool.entries) {
                        IconToggleButton(
                            checked = tool == option,
                            onCheckedChange = {
                                if (tool != option) {
                                    if (tool == PhotoTool.Crop) applyCrop()
                                    selectedCaption = -1
                                    tool = option
                                }
                            },
                            enabled = canEdit,
                        ) {
                            Icon(
                                photoToolIcons.getValue(option), stringResource(photoToolLabel(option)),
                                tint = if (tool == option) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                when (tool) {
                    PhotoTool.Crop -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { crop = full }, enabled = canEdit && crop != full) {
                            Text(stringResource(R.string.sugar_photo_crop_reset))
                        }
                        TextButton(
                            onClick = { applyCrop(); tool = PhotoTool.Draw },
                            enabled = canEdit && crop != appliedCrop,
                        ) { Text(stringResource(R.string.sugar_photo_crop_apply)) }
                    }
                    PhotoTool.Draw -> PhotoSizeSlider(R.string.sugar_photo_pen_width, penPixels.roundToInt(), penSize, canEdit) { penSize = it }
                    PhotoTool.Mosaic -> PhotoSizeSlider(R.string.sugar_photo_block_size, mosaicPixels, mosaicSize, canEdit) { mosaicSize = it }
                    PhotoTool.Text -> {
                        val pixels = selectedText?.size ?: captionPixels(textSize)
                        val value = ((pixels - minCaptionPixels) / (maxCaptionPixels - minCaptionPixels)).coerceIn(0f, 1f)
                        PhotoSizeSlider(R.string.sugar_photo_text_size, pixels.roundToInt(), value, canEdit) {
                            val caption = edits.getOrNull(selectedCaption) as? PhotoCaption
                            if (caption == null) textSize = it
                            else edits[selectedCaption] = caption.resize(captionPixels(it))
                        }
                    }
                }
            }
        }

        textAnchor?.let { anchor ->
            PhotoCaptionDialog(onCancel = { textAnchor = null }, onPlace = { value ->
                edits.add(PhotoCaption(value, anchor, appliedCrop, captionPixels(textSize)))
                selectedCaption = edits.lastIndex
                textAnchor = null
            })
        }
    }
}

@Composable
private fun PhotoSizeSlider(label: Int, pixels: Int, value: Float, enabled: Boolean, onChange: (Float) -> Unit) {
    val name = stringResource(label)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = MaterialTheme.typography.labelMedium)
        DSlider(
            value, onChange,
            Modifier.weight(1f).padding(horizontal = 12.dp).semantics { contentDescription = name },
            enabled = enabled,
        )
        Text(stringResource(R.string.sugar_photo_size_px, pixels), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun PhotoCaptionDialog(onCancel: () -> Unit, onPlace: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.sugar_photo_text)) },
        text = {
            OutlinedTextField(
                value = text, onValueChange = { if (it.length <= 200) text = it },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                label = { Text(stringResource(R.string.sugar_photo_text_label)) },
                maxLines = 4,
            )
            LaunchedEffect(Unit) { focus.requestFocus() }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.sugar_photo_cancel)) } },
        confirmButton = {
            TextButton(onClick = { onPlace(text.trim()) }, enabled = text.isNotBlank()) {
                Text(stringResource(R.string.sugar_photo_text_place))
            }
        },
    )
}

private fun photoToolLabel(tool: PhotoTool) = when (tool) {
    PhotoTool.Crop -> R.string.sugar_photo_crop
    PhotoTool.Draw -> R.string.sugar_photo_draw
    PhotoTool.Mosaic -> R.string.sugar_photo_mosaic
    PhotoTool.Text -> R.string.sugar_photo_text
}

private val PhotoUndoIcon = photoIcon("Undo") {
    moveTo(10f, 5f); lineTo(3f, 12f); lineTo(10f, 19f)
    moveTo(4f, 12f); lineTo(15f, 12f); curveTo(19f, 12f, 21f, 14f, 21f, 18f)
}

private val photoToolIcons = mapOf(
    PhotoTool.Crop to photoIcon("Crop") {
        moveTo(6f, 3f); lineTo(6f, 18f); lineTo(21f, 18f)
        moveTo(3f, 6f); lineTo(18f, 6f); lineTo(18f, 21f)
    },
    PhotoTool.Draw to photoIcon("Draw") {
        moveTo(4f, 20f); lineTo(5f, 15f); lineTo(16f, 4f); lineTo(20f, 8f)
        lineTo(9f, 19f); close()
        moveTo(13.5f, 6.5f); lineTo(17.5f, 10.5f)
    },
    PhotoTool.Mosaic to photoIcon("Mosaic") {
        moveTo(4f, 4f); lineTo(20f, 4f); lineTo(20f, 20f); lineTo(4f, 20f); close()
        moveTo(4f, 12f); lineTo(20f, 12f)
        moveTo(12f, 4f); lineTo(12f, 20f)
    },
    PhotoTool.Text to photoIcon("Text") {
        moveTo(4f, 7f); lineTo(4f, 5f); lineTo(20f, 5f); lineTo(20f, 7f)
        moveTo(12f, 5f); lineTo(12f, 19f)
        moveTo(9f, 19f); lineTo(15f, 19f)
    },
)

private fun photoIcon(name: String, draw: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .path(
            stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = draw,
        ).build()
