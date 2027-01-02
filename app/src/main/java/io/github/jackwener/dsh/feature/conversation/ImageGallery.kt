package io.github.jackwener.dsh.feature.conversation

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.ScreenOcr
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.workspace.WorkspaceFiles
import io.github.jackwener.dsh.feature.sessiondetails.renderSvgPreview
import kotlinx.coroutines.*
import kotlin.math.*

internal val LocalImageDraft = staticCompositionLocalOf<ComposerState?> { null }
private val ocr by lazy { ScreenOcr() }

internal fun decodePreview(source: ImageDecoder.Source, edge: Int): Bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
    val w = info.size.width.coerceAtLeast(1)
    val h = info.size.height.coerceAtLeast(1)
    val scale = (edge.toFloat() / maxOf(w, h)).coerceAtMost(1f)
    if (scale < 1f) decoder.setTargetSize((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
}

internal fun workspacePreviewBitmap(artifacts: WorkspaceArtifacts, path: String, edge: Int = 2048): Bitmap {
    val file = WorkspaceFiles.resolve(artifacts.root, path)
    require(file.isFile && file.canRead() && file.length() in 1..(24L * 1024 * 1024))
    if (path.endsWith(".svg", true)) {
        val source = WorkspaceFiles.readText(artifacts.root, path)
        require(source.exists && !source.truncated)
        val bitmap = renderSvgPreview(source.text)
        val scale = edge.toFloat() / maxOf(bitmap.width, bitmap.height)
        return if (scale >= 1f) bitmap else Bitmap.createScaledBitmap(bitmap,
            (bitmap.width * scale).roundToInt().coerceAtLeast(1), (bitmap.height * scale).roundToInt().coerceAtLeast(1), true)
    }
    return decodePreview(ImageDecoder.createSource(file), edge)
}

private class PhotoState {
    // A null step clears the crop. Selections and strokes share one chronological history.
    private val steps = mutableStateListOf<ImageMark?>()
    var cursor by mutableIntStateOf(0)
        private set
    val canRedo get() = cursor < steps.size
    val marks by derivedStateOf { steps.take(cursor).filterNotNull().filter { it.tool != ImageTool.Region } }
    val region by derivedStateOf { steps.take(cursor).lastOrNull { it == null || it.tool == ImageTool.Region } }
    val changed get() = cursor > 0
    fun add(mark: ImageMark?) {
        steps.subList(cursor, steps.size).clear()
        steps.add(mark)
        cursor++
    }
    fun undo() { cursor-- }
    fun redo() { cursor++ }
}

@Composable
internal fun DraftImageThumbnail(draft: ComposerState, image: ImageAttachment, index: Int, modifier: Modifier,
    shape: Shape, enabled: Boolean = true, scale: ContentScale = ContentScale.Crop) {
    var open by remember(draft, image) { mutableStateOf(false) }
    Image(image.thumb.asImageBitmap(), "${stringResource(R.string.menu_image)} ${index + 1}",
        modifier.pressable({ open = true }, shape, enabled, onClickLabel = stringResource(R.string.file_preview_zoom)),
        contentScale = scale)
    if (open) ImageGallery(1, 0, { image.decodeBitmap() }, { open = false }, draft = draft, original = image)
}

@Composable
private fun MarkupView(image: Bitmap, state: PhotoState, tool: ImageTool, color: Int, width: Float,
    busy: Boolean, close: () -> Unit, move: (Int) -> Unit) {
    val dismiss by rememberUpdatedState(close)
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember(image) { mutableStateOf(ImageZoom()) }
    var drag by remember(tool, color) { mutableStateOf<ImageMark?>(null) }
    var labelAt by remember { mutableStateOf<Offset?>(null) }
    val ratio = image.width.toFloat() / image.height
    val picture = remember(image) { image.asImageBitmap() }
    val area = imageBounds(viewport.toSize(), image.width, image.height)
    val input = when {
        busy -> Modifier
        tool == ImageTool.Browse -> Modifier.pointerInput(image) {
            detectTapGestures(onTap = { point ->
                if (zoom.inMargin(point, viewport, ratio)) dismiss()
            }, onDoubleTap = { pivot ->
                zoom = if (zoom.scale > 1.01f) ImageZoom() else zoom.transform(pivot, Offset.Zero, 2.5f, viewport, ratio)
            })
        }.pointerInput(image) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var swiping = zoom.scale == 1f
                var pan = Offset.Zero
                do {
                    val event = awaitPointerEvent()
                    if (event.changes.size > 1) swiping = false
                    val step = event.calculatePan()
                    pan += step
                    if (!swiping) {
                        val focus = event.calculateCentroid(useCurrent = false)
                        if (focus.isSpecified) zoom = zoom.transform(focus, step, event.calculateZoom(), viewport, ratio)
                    }
                    if (pan.getDistance() > viewConfiguration.touchSlop || event.changes.size > 1)
                        event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
                if (swiping && abs(pan.x) > max(48.dp.toPx(), abs(pan.y) * 1.4f)) move(if (pan.x < 0) 1 else -1)
            }
        }
        tool == ImageTool.Label -> Modifier.pointerInput(area) {
            detectTapGestures { if (it in area) labelAt = area.imagePoint(it) }
        }
        else -> Modifier.pointerInput(tool, color, area, width) {
            awaitEachGesture {
                val down = awaitFirstDown()
                if (down.position !in area) return@awaitEachGesture
                down.consume()
                val p = area.imagePoint(down.position)
                val ink = when (tool) {
                    ImageTool.Pen -> PhotoInk(area.penPoint(down.position), width, color)
                    ImageTool.Erase -> PhotoInk(area.penPoint(down.position), width * 3f, erase = true)
                    else -> null
                }
                var mark = ImageMark(tool, p, p, color, ink = ink, width = width)
                drag = mark
                try {
                    do {
                        val change = awaitPointerEvent().changes.singleOrNull() ?: return@awaitEachGesture
                        if (change.isConsumed) return@awaitEachGesture
                        ink?.extend(area.penPoint(change.position))
                        mark = mark.copy(to = area.imagePoint(change.position))
                        drag = mark
                        change.consume()
                    } while (change.pressed)
                    val ok = when (tool) {
                        ImageTool.Pen -> true
                        ImageTool.Erase -> state.marks.isNotEmpty()
                        ImageTool.Arrow, ImageTool.Line -> (mark.from - mark.to).getDistance() > .01f
                        else -> mark.bounds.width > .01f && mark.bounds.height > .01f
                    }
                    if (ok) state.add(mark)
                } finally { drag = null }
            }
        }
    }
    // Browse in viewport coordinates. Draw inside the transform so taps follow the zoomed image.
    Box(Modifier.fillMaxSize().onSizeChanged { viewport = it; zoom = zoom.clamp(it, ratio) }
        .then(if (tool == ImageTool.Browse) input else Modifier)) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            scaleX = zoom.scale; scaleY = zoom.scale; translationX = zoom.offset.x; translationY = zoom.offset.y
        }.then(if (tool == ImageTool.Browse) Modifier else input)) {
            Image(picture, stringResource(R.string.file_preview_zoom), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            Canvas(Modifier.fillMaxSize()) {
                val canvas = drawContext.canvas.nativeCanvas
                drawImageMarks(canvas, area, state.marks, drag?.takeIf { it.tool != ImageTool.Region })
                if (drag?.tool != ImageTool.Region) state.region?.let { drawImageMark(canvas, area, it) }
                else drag?.let { drawImageMark(canvas, area, it) }
            }
        }
    }
    labelAt?.let { at ->
        var text by remember { mutableStateOf("") }
        DDialog({ labelAt = null }, stringResource(R.string.sugar_photo_text_place), buttons = {
            DButton(stringResource(R.string.cancel), { labelAt = null }, variant = BtnVariant.Ghost)
            DButton(stringResource(R.string.menu_add), { state.add(ImageMark(ImageTool.Label, at, at, color, text.trim())); labelAt = null }, enabled = text.isNotBlank())
        }) { DInput(text, { text = it.take(48) }, placeholder = stringResource(R.string.sugar_photo_text_label)) }
    }
}

@Composable
private fun ComparisonView(left: Bitmap, right: Bitmap, start: Int) {
    var split by remember { mutableFloatStateOf(.5f) }
    val a = remember(left) { left.asImageBitmap() }
    val b = remember(right) { right.asImageBitmap() }
    Box(Modifier.fillMaxSize()) {
        val compare = stringResource(R.string.mark_compare)
        Canvas(Modifier.fillMaxSize().semantics { contentDescription = compare }.pointerInput(Unit) {
            detectDragGestures { change, _ -> split = (change.position.x / size.width).coerceIn(.01f, .99f); change.consume() }
        }) {
            val boundary = size.width * split
            for (image in listOf(a, b)) {
                val rect = imageBounds(size, image.width, image.height)
                clipRect(left = if (image === a) 0f else boundary, right = if (image === a) boundary else size.width) {
                    drawImage(image, dstOffset = rect.topLeft.round(), dstSize = rect.size.roundToIntSize(), filterQuality = FilterQuality.Medium)
                }
            }
            drawLine(Color.White, Offset(boundary, 0f), Offset(boundary, size.height), 2.dp.toPx())
            val handle = Offset(boundary, size.height * .81f)
            drawCircle(Color.White, 16.dp.toPx(), handle)
            for (i in listOf(-1, 1)) {
                val point = handle + Offset(i * 8.dp.toPx(), 0f)
                for (j in listOf(-1, 1)) drawLine(Color.Black, point, point + Offset(-i * 5.dp.toPx(), j * 5.dp.toPx()), 2.dp.toPx())
            }
        }
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            for (n in 1..2) Text("${stringResource(R.string.menu_image)} ${start + n}", Modifier.background(Color.Black.copy(.6f), Radius.md).padding(8.dp),
                style = DshType.xs13m, color = Color.White)
        }
    }
}

@Composable
private fun loadedPhoto(index: Int, load: (Int) -> Bitmap?): Result<Bitmap>? = key(index) {
    val result by produceState<Result<Bitmap>?>(null) {
        value = try { Result.success(withContext(Dispatchers.IO) { requireNotNull(load(index)) }) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { Result.failure(failure) }
            catch (failure: StackOverflowError) { Result.failure(failure) }
    }
    result
}

@Composable
internal fun DrawingSheet(draft: ComposerState, close: () -> Unit) {
    val config = androidx.compose.ui.platform.LocalConfiguration.current
    val aspect = (config.screenHeightDp - 180).coerceAtLeast(160) / config.screenWidthDp.toFloat()
    ImageGallery(1, 0, {
        val w = (COMPOSER_IMAGE_MAX_EDGE / max(1f, aspect)).roundToInt()
        Bitmap.createBitmap(w, (w * aspect).roundToInt(), Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.WHITE) }
    }, close, draft = draft, drawing = true)
}

@Composable
internal fun ImageGallery(count: Int, initial: Int, load: (Int) -> Bitmap?, onClose: () -> Unit,
    openFile: ((Int) -> Unit)? = null, draft: ComposerState? = LocalImageDraft.current, original: ImageAttachment? = null,
    drawing: Boolean = false) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val feedback = rememberFeedback()
    var page by remember { mutableIntStateOf(initial) }
    var tool by remember { mutableStateOf(if (drawing) ImageTool.Pen else ImageTool.Browse) }
    var color by remember { mutableIntStateOf(drawingColors[if (drawing) 0 else 3]) }
    var width by remember { mutableFloatStateOf(.007f) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var shapes by remember { mutableStateOf(false) }
    fun choose(next: ImageTool) { shapes = false; tool = next; status = "" }
    var recognized by remember { mutableStateOf<String?>(null) }
    var discard by remember { mutableStateOf(false) }
    val pages = remember { List(count) { PhotoState() } }
    val state = pages[page]
    val current = loadedPhoto(page, load)
    val image = current?.getOrNull()
    val compareIndex = if (page == 0) 1 else page - 1
    val comparing = tool == ImageTool.Compare && count > 1
    val reference = if (comparing) loadedPhoto(compareIndex, load) else null
    var saved by remember { mutableStateOf<List<ImageMark>?>(null) }
    fun close() {
        if (busy) return
        if (shapes) { shapes = false; return }
        if (pages.any { it.changed }) discard = true else onClose()
    }
    fun navigate(target: Int) {
        if (target !in pages.indices || busy) return
        page = target; choose(ImageTool.Browse)
    }
    fun runAction(block: suspend () -> Unit) {
        if (busy || image == null) return
        busy = true; status = ""
        scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { status = context.getString(R.string.mark_failed) }
            finally { busy = false }
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val marks = saved
        saved = null
        if (uri != null && image != null && marks != null) runAction {
            withContext(Dispatchers.IO) {
                val copy = markedBitmap(image, marks, null)
                requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { check(copy.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            }
            status = context.getString(R.string.mark_saved)
        }
    }
    Dialog(::close, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(c.bgBase).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(R.drawable.dsw_close_outline, ::close, contentDescription = stringResource(R.string.close))
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    DrawingToolbar(tool, !busy, shapes) { if (it == null) shapes = !shapes else choose(it) }
                }
                Box(Modifier.width(40.dp)) {
                    var more by remember { mutableStateOf(false) }
                    if (!drawing || state.marks.isNotEmpty()) {
                        IconBtn(R.drawable.dsw_ellipsis_vertical_outline, { more = true }, enabled = !busy,
                            contentDescription = stringResource(R.string.mark_options))
                        DMenu(more, { more = false }) {
                            if (!drawing) {
                                MenuItem(stringResource(R.string.mark_region), { more = false; choose(ImageTool.Region) }, selected = tool == ImageTool.Region)
                                if (count > 1) MenuItem(stringResource(R.string.mark_compare), {
                                    more = false
                                    choose(if (comparing) ImageTool.Browse else ImageTool.Compare)
                                }, selected = comparing)
                            }
                            if (openFile != null) MenuItem(stringResource(R.string.mark_original), { more = false; openFile(page) })
                            if (state.marks.isNotEmpty()) MenuItem(stringResource(R.string.mark_save_as), {
                                more = false
                                saved = state.marks.toList()
                                try { export.launch("SugarDot-${page + 1}.png") } catch (_: Exception) { saved = null; status = context.getString(R.string.mark_save_error) }
                            })
                        }
                    }
                }
            }
            if (busy || current == null || (comparing && reference == null)) LinearProgressIndicator(Modifier.fillMaxWidth())
            Box(Modifier.fillMaxWidth().weight(1f).background(if (drawing) c.bgBase else Color(0xff1c2028)).clipToBounds(), contentAlignment = Alignment.Center) {
                if (current?.isFailure == true || reference?.isFailure == true) Text(stringResource(R.string.mark_invalid), color = Color.White)
                else if (image != null) key(page) {
                    if (comparing) reference?.getOrNull()?.let { other ->
                        ComparisonView(if (page == 0) image else other, if (page == 0) other else image, min(page, compareIndex))
                    } else MarkupView(image, state, tool, color, width, busy, ::close) { navigate(page + it) }
                    if (!busy && (tool == ImageTool.Pen || tool == ImageTool.Erase || tool in markShapes)) {
                        DrawingWidth(width) { width = it }
                    }
                }
                DrawingShapes(tool, shapes, { shapes = false }, ::choose)
            }
            if (status.isNotBlank()) Text(status, Modifier.padding(10.dp), color = c.labelSecondary, style = DshType.xs13)
            if (drawing || tool == ImageTool.Pen || tool == ImageTool.Label || tool in markShapes || tool == ImageTool.Erase) {
                Box(Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.Center) {
                    DrawingPalette(color, !busy) {
                        color = it
                        if (tool == ImageTool.Erase || tool == ImageTool.Browse) choose(ImageTool.Pen)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                val region = state.region?.bounds
                if (!comparing) DrawingHistory(state.cursor > 0 && !busy, state.canRedo && !busy, state::undo, state::redo)
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (count > 1) {
                        DButton("‹", { navigate(page - 1) }, size = BtnSize.Sm, variant = BtnVariant.Outline, enabled = page > 0 && !busy)
                        Text("${page + 1}/$count", style = DshType.xs13, color = c.labelSecondary)
                        DButton("›", { navigate(page + 1) }, size = BtnSize.Sm, variant = BtnVariant.Outline, enabled = page + 1 < count && !busy)
                    }
                    if (!comparing && !drawing) {
                        if (region != null) DButton(stringResource(R.string.mark_clear), { state.add(null) }, size = BtnSize.Sm, variant = BtnVariant.Ghost, enabled = !busy)
                        DButton(stringResource(R.string.mark_ocr), { if (image != null) runAction {
                            val source = if (region == null) image else withContext(Dispatchers.Default) { markedBitmap(image, emptyList(), region) }
                            val text = ocr.read(source).joinToString("\n") { it.text }
                            if (text.isBlank()) status = context.getString(R.string.mark_no_text) else recognized = text
                        } }, size = BtnSize.Sm, variant = BtnVariant.Outline, enabled = image != null && !busy)
                    }
                }
                if (draft != null && !comparing) {
                    val action = when {
                        original != null -> if (region == null) R.string.sugar_photo_done else R.string.mark_use_region
                        region != null -> R.string.mark_add_region
                        else -> R.string.mark_add
                    }
                    DButton(stringResource(action), { if (image != null) runAction {
                        val marks = state.marks.toList()
                        if (original != null && !state.changed) {
                            onClose()
                            return@runAction
                        }
                        val output = withContext(Dispatchers.Default) { markedBitmap(image, marks, region) }
                        if (addBitmap(context, draft, output, replace = original)) {
                            draft.focusRequest++
                            feedback.show(context.getString(if (original == null) R.string.mark_added else R.string.mark_updated))
                            onClose()
                        } else status = context.getString(if (original == null) R.string.mark_add_failed else R.string.mark_update_failed)
                    } }, size = BtnSize.Sm, enabled = image != null && !busy && (!drawing || state.marks.isNotEmpty()))
                }
            }
        }
    }
    if (discard) DDialog({ discard = false }, stringResource(R.string.mark_discard), buttons = {
        DButton(stringResource(R.string.mark_continue), { discard = false }, variant = BtnVariant.Ghost)
        DButton(stringResource(R.string.mark_discard_action), onClose)
    }) {}
    recognized?.let { text ->
        DDialog({ recognized = null }, stringResource(R.string.mark_ocr_result), buttons = {
            DButton(stringResource(R.string.copy), { copyText(context, text) }, variant = BtnVariant.Ghost)
            if (draft != null && original == null) DButton(stringResource(R.string.mark_add), {
                draft.attachComponent(context.getString(R.string.mark_ocr_result), text)
                onClose()
            }) else DButton(stringResource(R.string.close), { recognized = null })
        }) { SelectionContainer { Text(text, color = c.labelPrimary, style = DshType.s14) } }
    }
}
