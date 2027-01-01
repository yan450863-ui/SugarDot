package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.*
import kotlinx.serialization.json.*
import java.util.UUID
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import kotlinx.coroutines.*
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.runtime.saveable.rememberSaveable
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.workspace.WorkspaceFiles

internal fun boardPhoto(context: android.content.Context, key: String) =
    java.io.File(context.noBackupFilesDir, "board-${UUID.nameUUIDFromBytes(key.toByteArray())}.jpg")

internal val LocalBoard = staticCompositionLocalOf<((String) -> Unit)?> { null }

private const val boardPhotoNote = "底图在画布左上角，宽 480 单位，等比缩放。"
private const val boardPrompt = "请用 canvas_update 合并我在画布上的编辑，保持对象 ID。若版本变化先核对差异。"

internal fun boardMessage(payload: String, request: String, target: String = "", photo: Boolean = false) =
    (if (photo) boardPhotoNote else "") + boardPrompt + target + "\n" + request.trim() + "\n" + payload

// Only collapse complete edits emitted by this editor. Leave ordinary text and pasted JSON alone.
internal fun splitBoardMessage(text: String): Pair<String, List<DraftComponent>> {
    if (boardPrompt !in text) return text to emptyList()
    val boards = mutableListOf<DraftComponent>()
    val lines = text.lines()
    val plain = mutableListOf<String>()
    var i = 0
    while (i < lines.size) {
        val start = i++
        if (lines[start].removePrefix(boardPhotoNote).startsWith(boardPrompt)) {
            var end = i + 1
            while (end < lines.size && !lines[end].startsWith("{\"elements\":") &&
                !lines[end].startsWith("{\"region\":") && !lines[end].removePrefix(boardPhotoNote).startsWith(boardPrompt)) end++
            val data = lines.getOrNull(end)?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
            if (data != null && data["elements"] is JsonArray && data.s("fallback") != null) {
                boards += DraftComponent("协作画布", lines.subList(start, end + 1).joinToString("\n"),
                    data.s("region").orEmpty(), lines.subList(i, end).joinToString("\n"))
                i = end + 1
                continue
            }
        }
        plain += lines[start]
    }
    return plain.joinToString("\n").trimEnd() to boards
}

private enum class Tool(val title: String) {
    Select("选择"), Multi("多选和框选"), Pen("画笔"), Box("矩形"), Oval("椭圆"), Diamond("菱形"), Erase("橡皮擦"), Arrow("箭头"), Line("直线"), Label("文字"), Pan("平移")
}

private val boardColorNames = mapOf("default" to "墨色", "accent" to "蓝色", "success" to "绿色",
    "warning" to "橙色", "error" to "红色", "muted" to "灰色")

@Composable
private fun RowScope.BoardActionRow(activeId: String?, count: Int, actions: @Composable RowScope.() -> Unit) {
    val scroll = rememberScrollState()
    LaunchedEffect(activeId, count) { scroll.scrollTo(0) }
    Row(Modifier.weight(1f).horizontalScroll(scroll),
        verticalAlignment = Alignment.CenterVertically, content = actions)
}

// Keep the drawing viewport fixed throughout selection and drag, including locked groups.
@Composable
private fun BoardColors(palette: Map<String, Color>, current: String, enabled: Boolean, select: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        palette.forEach { (name, tint) ->
            val chosen = current == name
            val ink = if (enabled) tint else tint.copy(alpha = .42f)
            Box(Modifier.size(48.dp).choiceTile(chosen, CircleShape, enabled = enabled, role = Role.RadioButton) { select(name) }
                .semantics { contentDescription = boardColorNames.getValue(name) }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(29.dp).border(1.5.dp, if (chosen) ink else Color.Transparent, CircleShape))
                Box(Modifier.size(21.dp).background(ink, CircleShape))
            }
        }
    }
}

internal fun boardPatch(id: String, original: CanvasRegion?, items: List<CanvasElement>): String = buildJsonObject {
    if (original != null) { put("region", id); put("revision", original.revision) }
    val before = original?.elements.orEmpty().associateBy { it.id }
    putJsonArray("elements") {
        items.filter { before[it.id] != it }.forEach { item ->
            val raw = Json.encodeToJsonElement(CanvasElement.serializer(), item).jsonObject.toMutableMap()
            if (before[item.id]?.locked == true && !item.locked) raw["locked"] = JsonPrimitive(false)
            if (item.hasBox) { raw["x"] = JsonPrimitive(item.x); raw["y"] = JsonPrimitive(item.y) }
            add(if (item.type == "shape") JsonObject(raw + ("shape" to JsonPrimitive(item.shape))) else JsonObject(raw))
        }
    }
    if (original != null) putJsonArray("remove") { (before.keys - items.map { it.id }.toSet()).forEach { add(it) } }
    put("fallback", original?.fallback ?: "共同编辑的草图")
}.toString()

private fun Offset.point() = CanvasPoint(x.coerceIn(0f,4096f), y.coerceIn(0f,4096f))
private fun CanvasElement.hit(p: Offset): Boolean {
    if (hasBox) return Rect(x,y,x+width,y+height).inflate(5f).contains(p)
    return points.zipWithNext().any { (a,b) ->
        val start = Offset(a.x,a.y)
        val delta = Offset(b.x,b.y) - start
        val q = p - start
        val t = ((q.x * delta.x + q.y * delta.y) / delta.getDistanceSquared().coerceAtLeast(.01f)).coerceIn(0f,1f)
        (q - delta * t).getDistance() < 10f
    }
}

@Composable
internal fun BoardEditor(composer: ComposerState, id: String, original: CanvasRegion?, canAttach: () -> Boolean,
    aiRunning: Boolean = false, close: () -> Unit) {
    val colors = Dsh.colors
    val context = LocalContext.current
    val feedback = rememberFeedback()
    val prefs = remember { context.getSharedPreferences("board-drafts", 0) }
    val key = "${composer.sessionId}/$id"
    val legacyKey = "${composer.sessionId}/$id/${original?.revision ?: 0}"
    var items by remember(key) { mutableStateOf(runCatching {
        val raw = prefs.getString(key, null) ?: prefs.getString(legacyKey, null)
        Json.decodeFromString<List<CanvasElement>>(requireNotNull(raw)).also { list -> require(list.boardValid()) }
    }.getOrNull() ?: original?.elements.orEmpty()) }
    var appliedRevision by remember(key) {
        mutableIntStateOf(prefs.getInt("$key/revision", original?.revision ?: 0))
    }
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    val photoFile = remember(key) { boardPhoto(context,key) }
    var photo by remember(key) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(key) { photo = withContext(Dispatchers.IO) { if (photoFile.exists()) BitmapFactory.decodeFile(photoFile.path) else null } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            saving = true
            try {
                val image = loadImage(context, uri) ?: return@launch
                photo = withContext(Dispatchers.IO) {
                    val bytes = Base64.decode(image.base64, Base64.DEFAULT)
                    photoFile.writeBytes(bytes)
                    prefs.edit().putString(key,Json.encodeToString(items)).apply()
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            } finally { saving = false }
        }
    }
    val undo = remember(key) { mutableStateListOf<List<CanvasElement>>().apply {
        val raw = prefs.getString("$key/history", null) ?: prefs.getString("$legacyKey/history", null)
        runCatching { Json.decodeFromString<List<List<CanvasElement>>>(requireNotNull(raw)).filter { it.boardValid() } }
            .getOrNull()?.let { addAll(it.takeLast(12)) }
    } }
    val redo = remember(key) { mutableStateListOf<List<CanvasElement>>() }
    var aiBatchOpen by remember(key) { mutableStateOf(false) }
    var selection by remember(key) { mutableStateOf(emptySet<String>()) }
    val active = items.firstOrNull { it.id in selection }
    val locked = items.any { it.id in selection && it.locked }
    var tool by remember { mutableStateOf(Tool.Select) }
    var styles by remember { mutableStateOf(false) }
    var snap by rememberSaveable { mutableStateOf(true) }
    var menu by remember { mutableStateOf(false) }
    var layers by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    var confirmRemovePhoto by remember { mutableStateOf(false) }
    var aiEdit by remember { mutableStateOf(false) }
    var align by remember { mutableStateOf(false) }
    var copiedStyle by remember { mutableStateOf<CanvasElement?>(null) }
    var color by remember { mutableStateOf("accent") }
    val palette = mapOf("default" to colors.labelPrimary, "accent" to colors.info, "success" to colors.success,
        "warning" to colors.warnLabel, "error" to colors.error, "muted" to colors.labelSecondary)
    var edit by remember { mutableStateOf<CanvasElement?>(null) }
    var pending by remember { mutableStateOf<CanvasElement?>(null) }
    var moving by remember(key) { mutableStateOf<List<CanvasElement>?>(null) }
    var marquee by remember(key) { mutableStateOf<Rect?>(null) }
    fun notify(message: String) = android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
    fun save(next: List<CanvasElement>, revision: Int? = null) {
        items = next
        prefs.edit().putString(key,Json.encodeToString(next)).putString("$key/history",Json.encodeToString(undo.takeLast(12)))
            .apply { if (revision != null) putInt("$key/revision", revision) }.apply()
    }
    fun commit(next: List<CanvasElement>) {
        if (next == items) return
        if (!next.boardValid()) { notify("图形超出范围或连接不完整"); return }
        undo.add(items)
        if (undo.size > 48) undo.removeAt(0)
        redo.clear()
        save(next)
    }
    fun upsert(item: CanvasElement) = commit(if (items.any { it.id == item.id }) items.map { if (it.id == item.id) item else it } else items + item)
    fun erase(ids: Set<String>) {
        val targets = items.withGroups(ids)
        val removed = items.filter { it.id in targets || it.from in targets || it.to in targets }
        if (removed.any { it.locked }) { notify("请先解锁对象"); return }
        commit(items - removed.toSet())
        selection = emptySet()
    }
    fun updateSelected(update: (CanvasElement) -> CanvasElement) = commit(items.map { if (it.id in selection) update(it) else it })
    LaunchedEffect(original?.revision, aiRunning) {
        val incoming = original ?: return@LaunchedEffect
        if (incoming.revision <= appliedRevision) {
            if (!aiRunning) aiBatchOpen = false
            return@LaunchedEffect
        }
        if (incoming.elements != items) {
            if (!aiBatchOpen) {
                undo.add(items)
                if (undo.size > 48) undo.removeAt(0)
                redo.clear()
                aiBatchOpen = true
            }
            save(incoming.elements, incoming.revision)
            selection = emptySet()
        } else {
            prefs.edit().putInt("$key/revision", incoming.revision).apply()
            appliedRevision = incoming.revision
        }
        appliedRevision = incoming.revision
        if (!aiRunning) aiBatchOpen = false
    }
    val measurer = rememberTextMeasurer()
    val exportMeasurer = rememberTextMeasurer(cacheSize = 0)
    fun addToDraft(action: suspend () -> Boolean) {
        scope.launch {
            saving = true
            try {
                if (action()) {
                    feedback.show(context.getString(R.string.mark_added))
                    close()
                } else notify(context.getString(R.string.mark_add_failed))
            } finally { saving = false }
        }
    }
    var start by remember(key,photo) { mutableStateOf(boardFrame(items, photo)) }
    var zoom by remember(key) { mutableFloatStateOf(1f) }
    var pan by remember(key) { mutableStateOf(Offset.Zero) }
    fun fit() { start = boardFrame(items, photo); pan = Offset.Zero; zoom = 1f }
    var exportType by rememberSaveable { mutableStateOf(BoardOutput.Png) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == android.app.Activity.RESULT_OK && uri != null) scope.launch {
            saving = true
            val content = items
            val image = photo
            try {
                withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use {
                        writeBoard(it,exportType,content,image,palette,colors.labelPrimary,colors.bgModule,exportMeasurer)
                    }
                }
                notify("画布已导出")
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notify("画布导出失败") }
            finally { saving = false }
        }
    }
    var imported by remember { mutableStateOf<Pair<BoardFile, ByteArray?>?>(null) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            saving = true
            try {
                imported = withContext(Dispatchers.IO) {
                    val bytes = requireNotNull(context.contentResolver.openInputStream(uri)).use { WorkspaceFiles.readLimited(it, 8_388_609) }
                    require(bytes.size <= 8_388_608)
                    val board = parseBoardFile(bytes.toString(Charsets.UTF_8))
                    board to board.photoBytes()
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notify("画布文件无效或过大") }
            finally { saving = false }
        }
    }
    Dialog({ if (!saving) close() }, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(colors.bgBase).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                IconBtn(R.drawable.dsw_close_outline, close, contentDescription = stringResource(R.string.close), enabled = !saving)
                Spacer(Modifier.weight(1f))
                DButton(stringResource(R.string.mark_add), {
                    val content = items
                    val image = photo
                    addToDraft {
                        val bitmap = withContext(Dispatchers.Default) {
                            boardBitmap(content, image, palette, colors.labelPrimary, colors.bgModule, exportMeasurer, COMPOSER_IMAGE_MAX_EDGE)
                        }
                        addBitmap(context, composer, bitmap, canAttach = canAttach)
                    }
                }, size = BtnSize.Sm, variant = BtnVariant.Outline, enabled = !saving && (items.isNotEmpty() || photo != null))
                DButton(stringResource(if (selection.isEmpty()) R.string.board_share else R.string.board_selected), { aiEdit = true }, size = BtnSize.Sm,
                    enabled = items.isNotEmpty() && !saving && !locked)
                Box {
                    IconBtn(R.drawable.dsw_ellipsis_vertical_outline, { menu = true }, contentDescription = stringResource(R.string.board_menu), enabled = !saving)
                    DMenu(menu,{ menu = false }) {
                        MenuItem("适应全部",{ menu = false; fit() })
                        MenuItem("图层",{ menu = false; layers = true }, enabled = items.isNotEmpty())
                        MenuItem("历史版本",{ menu = false; history = true }, enabled = undo.isNotEmpty())
                        MenuItem("自动吸附",{ snap = !snap }, selected = snap)
                        MenuItem("导入画布",{ menu = false; importer.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) })
                        for (kind in BoardOutput.entries) MenuItem("导出" + kind.title, {
                            menu = false; exportType = kind
                            val intent = android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT)
                                .addCategory(android.content.Intent.CATEGORY_OPENABLE).setType(kind.mime)
                                .putExtra(android.content.Intent.EXTRA_TITLE, "糖点画布." + kind.extension)
                            try { exporter.launch(intent) } catch (_: Exception) { notify("无法打开保存位置") }
                        }, enabled = items.isNotEmpty() || photo != null)
                    }
                }
            }
            if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds().background(colors.bgModule)) {
                val picture = remember(photo) { photo?.asImageBitmap() }
                val photoHeight = picture?.let { (480f * it.height / it.width).coerceIn(1f,4096f) } ?: 0f
                val frame = start
                val scale = minOf(constraints.maxWidth / maxOf(512f,frame.width+32f), constraints.maxHeight / maxOf(480f,frame.height+32f)).coerceAtLeast(.01f) * zoom
                val center = Offset(constraints.maxWidth / 2f,constraints.maxHeight / 2f)
                val origin = center + pan - (if (picture == null && original == null && start.width == 64f) Offset(240f, maxOf(260f, center.y / scale.coerceAtLeast(.01f) * zoom - 12f)) else frame.center) * scale
                val preview = moving ?: pending?.let { p -> items.filterNot { it.id == p.id } + p } ?: items
                val drawing = remember(preview) { CanvasDrawing(preview) }
                val input = if (saving) Modifier else if (tool == Tool.Pan) Modifier.pointerInput(key, center) {
                    detectTransformGestures { centroid, shift, factor, _ ->
                        val next = (zoom * factor).coerceIn(.25f, 6f)
                        pan = centroid - center + shift - (centroid - center - pan) * (next / zoom)
                        zoom = next
                    }
                } else Modifier.pointerInput(key,tool,scale,origin) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        val first = (down.position - origin) / scale
                        val ordered = items.sortedBy { it.layer }
                        val hit = ordered.lastOrNull { it.hasBox && it.hit(first) } ?: ordered.lastOrNull { item ->
                            if (item.from == null) item.hit(first) else {
                                val from = items.find { it.id == item.from }
                                val to = items.find { it.id == item.to }
                                from != null && to != null && item.copy(points = listOf(CanvasPoint(from.x+from.width/2,from.y+from.height/2)) +
                                    item.points + CanvasPoint(to.x+to.width/2,to.y+to.height/2)).hit(first)
                            }
                        }
                        val uid = UUID.randomUUID().toString()
                        val targets = if (hit == null) emptySet() else items.withGroups(setOf(hit.id))
                        val picking = tool == Tool.Select || tool == Tool.Multi
                        val dragging = if (hit?.id in selection) selection else targets
                        if (tool == Tool.Select) selection = dragging
                        val path = mutableListOf(first.point())
                        var finished = false
                        try {
                            while (true) {
                                val p = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (p.isConsumed) break
                                p.consume()
                                val end = (p.position - origin) / scale
                                val delta = end - first
                                if (delta.getDistance() > 3f || pending != null) {
                                    val box = Rect(minOf(first.x,end.x),minOf(first.y,end.y),maxOf(first.x,end.x),maxOf(first.y,end.y))
                                    pending = when (tool) {
                                        Tool.Select, Tool.Multi -> {
                                            if (hit == null) marquee = box
                                            else {
                                                selection = dragging
                                                moving = items.moveSelection(dragging,delta,if (snap) 6.dp.toPx()/scale else 0f)
                                            }
                                            null
                                        }
                                        Tool.Box, Tool.Oval, Tool.Diamond -> CanvasElement(uid,"shape",if (tool == Tool.Box) "rounded" else if (tool == Tool.Diamond) "diamond" else "ellipse",box.left,box.top,box.width,box.height,color=color)
                                        Tool.Pen -> {
                                            path.add(end.point())
                                            if (path.size > 64) { val kept = path.filterIndexed { i,_ -> i % 2 == 0 }; path.clear(); path.addAll(kept) }
                                            CanvasElement(uid,"line",color=color,points=if (path.size <= 32) path.toList() else List(32) { path[it*path.lastIndex/31] })
                                        }
                                        Tool.Arrow, Tool.Line -> {
                                            val to = ordered.lastOrNull { it.hasBox && it.hit(end) }
                                            val edge = CanvasElement(uid,if (tool == Tool.Arrow) "arrow" else "line",color=color)
                                            if (hit?.hasBox == true && to != null && hit != to) edge.copy(from=hit.id,to=to.id)
                                            else edge.copy(points=listOf(first.point(),end.point()))
                                        }
                                        else -> null
                                    }?.takeIf { it.valid() }
                                }
                                if (!p.pressed) { finished = true; break }
                            }
                        } finally {
                            if (finished) {
                                if (picking) {
                                    when {
                                        moving != null -> commit(requireNotNull(moving))
                                        marquee != null -> selection = items.inFrame(requireNotNull(marquee))
                                        tool == Tool.Multi && hit != null -> selection = if (hit.id in selection) selection - targets else selection + targets
                                        hit == null -> selection = emptySet()
                                        else -> selection = targets
                                    }
                                }
                                if (tool == Tool.Erase && hit != null) erase(targets)
                                if (tool == Tool.Label && items.size < 64) edit = CanvasElement(uid,"text",x=first.x.coerceIn(0f,3916f),y=first.y.coerceIn(0f,4044f),width=180f,height=52f,color=color)
                                pending?.let { if (items.size < 64 || it.id == hit?.id) { upsert(it); selection = setOf(it.id) } }
                            }
                            pending = null; moving = null; marquee = null
                        }
                    }
                }
                Canvas(Modifier.fillMaxSize().then(input)) {
                    val gap = 22.dp.toPx()
                    var x = origin.x % gap
                    while (x < size.width) {
                        var y = origin.y % gap
                        while (y < size.height) { drawCircle(colors.labelSecondary.copy(alpha=.19f), .85.dp.toPx(), Offset(x,y)); y += gap }
                        x += gap
                    }
                    withTransform({ translate(origin.x,origin.y); scale(scale,scale,Offset.Zero) }) {
                        if (picture != null) drawImage(picture,dstSize=IntSize(480,photoHeight.toInt()))
                        drawing.draw(this,palette,colors.labelPrimary,colors.bgModule,measurer,1.sp.toPx()/scale)
                        val contour = Stroke(1.5.dp.toPx()/scale, pathEffect=PathEffect.dashPathEffect(floatArrayOf(6f,4f)))
                        for (item in preview.filter { it.id in selection }) {
                            val rect = item.frame?.inflate(5f) ?: continue
                            drawRoundRect(if (item.locked) colors.warnLabel else colors.selectionAccent,rect.topLeft,rect.size,CornerRadius(8f),contour)
                        }
                        for ((edge, points) in drawing.connectors) if (edge.id in selection) {
                            points.forEach { drawCircle(colors.selectionAccent, 4.dp.toPx()/scale, it) }
                        }
                        marquee?.let { drawRect(colors.info.copy(alpha=.1f),it.topLeft,it.size); drawRect(colors.info,it.topLeft,it.size,style=contour) }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                DrawingHistory(undo.isNotEmpty() && !saving && !aiRunning, redo.isNotEmpty() && !saving && !aiRunning,
                    undo = { redo.add(items); save(undo.removeAt(undo.lastIndex)); selection = emptySet() },
                    redo = { undo.add(items); save(redo.removeAt(redo.lastIndex)); selection = emptySet() })
                if (active != null && !locked) IconBtn(R.drawable.dsw_trash_outline, { erase(selection) },
                    contentDescription = stringResource(R.string.delete), iconSize = 19.dp, tint = colors.error, enabled = !saving)
                BoardActionRow(active?.id, selection.size) {
                if (active == null) {
                    TextButton({ if (photo == null) pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        else confirmRemovePhoto = true },enabled=!saving) { Text(if (photo==null) "底图" else "移除底图") }
                    TextButton({ if (items.isNotEmpty()) layers = true }, enabled = items.isNotEmpty()) { Text("图层") }
                    TextButton({ fit() }) { Text("适应全部") }
                } else {
                    TextButton({ selection = emptySet() }) { Text("已选 "+selection.size) }
                    if (selection.size == 1 && !locked) {
                        TextButton({ styles=true }) { Text("样式") }
                        TextButton({ edit=active }) { Text("改字") }
                    }
                    if (selection.size > 1 && !locked) {
                        TextButton({ align=true }) { Text("对齐") }
                        val grouped = active.group != null && items.filter { it.id in selection }.all { it.group == active.group }
                        TextButton({
                            val group = if (grouped) null else UUID.randomUUID().toString()
                            updateSelected { it.copy(group=group) }
                        }) { Text(if (grouped) "取消组合" else "组合") }
                        val nodes = selection.mapNotNull { id -> items.find { it.id == id && it.hasBox } }
                        if (nodes.size >= 2) TextButton({
                            val edges = nodes.zipWithNext().filter { (a,b) -> items.none { it.from == a.id && it.to == b.id } }
                                .map { (a,b) -> CanvasElement(UUID.randomUUID().toString(),"arrow",from=a.id,to=b.id,color=color) }
                            commit(items + edges)
                        }) { Text("自动连线") }
                    }
                    TextButton({ updateSelected { it.copy(locked = !locked) } }) { Text(if(locked) "解锁" else "锁定") }
                    TextButton({ items.duplicateSelection(selection)?.let { (next, ids) -> commit(next); selection=ids }
                        ?: notify("画布最多放置 64 个对象") }) { Text("复制") }
                    if (!locked) {
                        TextButton({ copiedStyle = active; notify("已复制样式") }) { Text("复制样式") }
                        copiedStyle?.let { style -> TextButton({ updateSelected { it.copyAppearance(style) } }) { Text("应用样式") } }
                    }
                }
                TextButton({ zoom = (zoom / 1.25f).coerceAtLeast(.25f) }) { Text("−") }
                TextButton({ fit() }) { Text("${(zoom * 100).toInt()}%") }
                TextButton({ zoom = (zoom * 1.25f).coerceAtMost(6f) }) { Text("+") }
                Text("${items.size}/64",style=DshType.xs13,color=colors.labelSecondary)
                }
            }
            if (styles && active != null) BoardStyleDialog(active, { styles = false }) { upsert(it); styles = false }
            BoardColors(palette, active?.color ?: color, !locked) { name ->
                color = name
                updateSelected { it.copy(color = name) }
            }
            Row(Modifier.fillMaxWidth().padding(6.dp).background(colors.bgModule, CircleShape).horizontalScroll(rememberScrollState()).padding(4.dp)) {
                Tool.entries.forEach { option ->
                    val chosen = tool == option
                    val tint = if (chosen) colors.onSelectionAccent else colors.labelPrimary
                    Box(Modifier.size(46.dp).background(if (chosen) colors.selectionAccent else Color.Transparent,CircleShape)
                        .semantics { contentDescription=option.title; selected=chosen }.clickable { tool=option; if (option != Tool.Multi) selection=emptySet() },contentAlignment=Alignment.Center) {
                        Canvas(Modifier.size(21.dp)) {
                            val u = size.width/24f
                            val stroke = Stroke(1.8f*u,cap=StrokeCap.Round,join=StrokeJoin.Round)
                            fun line(vararg xy: Int) {
                                val path = Path().apply { moveTo(xy[0]*u,xy[1]*u); for (i in 2 until xy.size step 2) lineTo(xy[i]*u,xy[i+1]*u) }
                                drawPath(path,tint,style=stroke)
                            }
                            when (option) {
                                Tool.Select -> line(4,3,21,10,14,13,18,20,15,22,11,15,6,20,4,3)
                                Tool.Multi -> { drawRect(tint,Offset(3*u,3*u),Size(18*u,18*u),style=Stroke(1.7f*u,pathEffect=PathEffect.dashPathEffect(floatArrayOf(4f*u,3f*u)))) }
                                Tool.Pen -> { line(3,21,4,16,17,3,21,7,8,20,3,21); line(14,6,18,10) }
                                Tool.Box -> drawRoundRect(tint,Offset(3*u,4*u),Size(18*u,16*u),CornerRadius(3*u),stroke)
                                Tool.Diamond -> line(12,2,22,12,12,22,2,12,12,2)
                                Tool.Erase -> { line(3,14,14,3,21,10,10,21,3,14); line(8,9,15,16); line(10,21,22,21) }
                                Tool.Oval -> drawCircle(tint,9*u,style=stroke)
                                Tool.Line -> line(4,20,20,4)
                                Tool.Arrow -> { line(4,20,20,4); line(10,4,20,4,20,14) }
                                Tool.Label -> { line(4,8,4,4,20,4,20,8); line(12,4,12,20); line(8,20,16,20) }
                                Tool.Pan -> { line(12,2,12,22); line(2,12,22,12); line(8,6,12,2,16,6); line(8,18,12,22,16,18); line(6,8,2,12,6,16); line(18,8,22,12,18,16) }
                            }
                        }
                    }
                }
            }
        }
        if (confirmRemovePhoto) DDialog({ confirmRemovePhoto = false }, "移除底图？", buttons = {
            DButton("取消", { confirmRemovePhoto = false }, variant = BtnVariant.Ghost)
            DButton("移除", {
                if (!photoFile.exists() || photoFile.delete()) photo = null else notify("底图未能移除")
                confirmRemovePhoto = false
            })
        }) { Text("图形和批注会保留。历史版本无法还原底图。", style = DshType.s14, color = colors.labelSecondary) }
        if (align) DDialog({ align = false }, "对齐与分布", buttons = {
            DButton("取消", { align = false }, variant = BtnVariant.Ghost)
        }) {
            BoardAlign.entries.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    pair.forEach { action ->
                        DButton(action.title, { commit(items.arrange(selection, action)); align = false }, Modifier.weight(1f),
                            variant = BtnVariant.Outline, size = BtnSize.Sm,
                            enabled = action !in listOf(BoardAlign.Across, BoardAlign.Down) || selection.size >= 3)
                    }
                }
            }
        }
        if (layers) DDialog({ layers = false }, "图层", buttons = {
            DButton("完成", { layers = false }, size = BtnSize.Sm)
        }) {
            val ordered = items.sortedByDescending { it.layer }
            for (item in ordered) key(item.id) {
                val kind = when (item.type) { "text" -> "文字"; "arrow" -> "箭头"; "line" -> "线条"; else -> "形状" }
                Row(Modifier.fillMaxWidth().background(if (item.id in selection) colors.selectedFill else colors.bgLayer2, Radius.md),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(item.text.ifBlank { kind }, Modifier.weight(1f).clickable {
                        selection = items.withGroups(setOf(item.id)); tool = Tool.Select; layers = false
                    }.padding(8.dp), style = DshType.s14m, maxLines = 2, color = colors.labelPrimary)
                    TextButton({ upsert(item.copy(layer = (items.maxOf { it.layer } + 1).coerceAtMost(1000))) },
                        enabled = !item.locked && item.layer < 1000) { Text("置顶") }
                    TextButton({ upsert(item.copy(layer = (items.minOf { it.layer } - 1).coerceAtLeast(-1000))) },
                        enabled = !item.locked && item.layer > -1000) { Text("置底") }
                    TextButton({ upsert(item.copy(locked = !item.locked)) }) { Text(if (item.locked) "解锁" else "锁定") }
                }
            }
        }
        if (history) DDialog({ history = false }, "图形历史", buttons = {
            DButton("取消", { history = false }, size = BtnSize.Sm, variant = BtnVariant.Ghost)
        }) {
            val snapshots = undo.takeLast(12).asReversed()
            snapshots.forEachIndexed { index, snapshot ->
                Column(Modifier.fillMaxWidth().clickable {
                    commit(snapshot); selection = emptySet(); history = false; fit()
                }.padding(6.dp)) {
                    Text("前 ${index + 1} 步 · ${snapshot.size} 个对象", style = DshType.xs13m, color = colors.labelPrimary)
                    val drawing = remember(snapshot) { CanvasDrawing(snapshot) }
                    Canvas(Modifier.fillMaxWidth().height(88.dp)) {
                        val b = drawing.bounds
                        val scale = minOf(size.width / b.width, size.height / b.height)
                        val shift = center - b.center * scale
                        withTransform({ translate(shift.x, shift.y); scale(scale,scale,Offset.Zero) }) {
                            drawing.draw(this,palette,colors.labelPrimary,colors.bgModule,measurer,1f)
                        }
                    }
                }
            }
        }
        if (aiEdit) {
            var request by remember { mutableStateOf(composer.components.find { it.boardId == id }?.request.orEmpty()) }
            DDialog({ if (!saving) aiEdit = false }, stringResource(if (selection.isEmpty()) R.string.board_share else R.string.board_selected), buttons = {
                DButton(stringResource(R.string.cancel), { aiEdit = false }, variant = BtnVariant.Ghost, enabled = !saving)
                DButton(stringResource(R.string.mark_add), {
                    val target = if (selection.isEmpty()) "" else "只调整以下对象 ID：${selection.joinToString()}。其他对象与连接关系保持不变。"
                    val payload = boardPatch(id, original, items)
                    val message = boardMessage(payload, request, target, photo != null)
                    val background = photo
                    addToDraft {
                        val previous = composer.images.find { it.boardId == id }
                        if (background != null) {
                            if (!addBitmap(context, composer, background, previous, id, canAttach = canAttach)) return@addToDraft false
                        } else if (previous != null) composer.images.remove(previous)
                        composer.attachComponent(context.getString(R.string.software_skill_canvas), message, id, request.trim())
                        true
                    }
                }, enabled = !saving)
            }) {
                DInput(request, { request = it.take(500) }, placeholder = stringResource(R.string.board_request), singleLine = false)
                if (photo != null) Text(stringResource(R.string.board_with_photo), color = colors.labelSecondary, style = DshType.xs13)
            }
        }
        imported?.let { (board, bytes) ->
            DDialog({ imported = null }, "导入 ${board.elements.size} 个对象？", buttons = {
                DButton("取消", { imported = null }, variant = BtnVariant.Ghost)
                DButton("导入", {
                    imported = null
                    scope.launch {
                        saving = true
                        try {
                            val loaded = withContext(Dispatchers.IO) {
                                if (bytes != null) {
                                    val decoded = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                                    val target = android.util.AtomicFile(photoFile)
                                    val out = target.startWrite()
                                    try { out.write(bytes); target.finishWrite(out) }
                                    catch (e: Exception) { target.failWrite(out); throw e }
                                    decoded
                                } else { if (photoFile.exists()) check(photoFile.delete()); null }
                            }
                            photo = loaded
                            commit(board.elements)
                            selection = emptySet(); fit()
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { notify("导入失败") }
                        finally { saving = false }
                    }
                })
            }) { Text("将替换当前草稿和底图。图形可从历史恢复，底图请先导出备份。") }
        }
        edit?.let { element ->
            var label by remember(element) { mutableStateOf(element.text) }
            AlertDialog(onDismissRequest={edit=null},text={ OutlinedTextField(label,{ label=it.take(240) },label={ Text("文字") }) },
                confirmButton={ TextButton({ upsert(element.copy(text=label));selection=setOf(element.id);edit=null },enabled=label.isNotBlank() || element.type!="text") { Text("确定") } },
                dismissButton={ TextButton({edit=null}) { Text("取消") } })
        }
    }
}

@Composable
private fun BoardStyleDialog(item: CanvasElement, dismiss: () -> Unit, apply: (CanvasElement) -> Unit) {
    var draft by remember(item) { mutableStateOf(item) }
    AlertDialog(onDismissRequest = dismiss, title = { Text("对象样式") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (item.type != "text") {
                Text("描边宽度")
                Segmented(listOf("细", "中", "粗"), draft.stroke - 1, { draft = draft.copy(stroke = it + 1) })
                Segmented(listOf("实线", "虚线"), if (draft.dashed) 1 else 0, { draft = draft.copy(dashed = it == 1) })
            }
            if (item.type == "shape") {
                Text("填充")
                val fills = listOf("none", "auto", "solid")
                Segmented(listOf("透明", "浅色", "浓色"), fills.indexOf(draft.fill), { draft = draft.copy(fill = fills[it]) })
                if (item.shape in listOf("rounded", "rectangle")) {
                    Segmented(listOf("直角", "圆角"), if (draft.shape == "rounded") 1 else 0,
                        { draft = draft.copy(shape = if (it == 1) "rounded" else "rectangle") })
                }
            }
            if (item.text.isNotEmpty()) {
                val fonts = listOf("label", "body", "title", "mono", "art")
                Segmented(listOf("小字", "正文", "标题", "等宽", "斜体"), fonts.indexOf(draft.font), { draft = draft.copy(font = fonts[it]) })
            }
            Text("不透明度 ${draft.opacity}%")
            DSlider(draft.opacity.toFloat(), { draft = draft.copy(opacity = it.toInt()) }, valueRange = 10f..100f)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("图层 ${draft.layer}", Modifier.weight(1f))
                TextButton({ draft = draft.copy(layer = draft.layer - 1) }, enabled = draft.layer > -1000) { Text("下移") }
                TextButton({ draft = draft.copy(layer = draft.layer + 1) }, enabled = draft.layer < 1000) { Text("上移") }
            }
        }
    }, confirmButton = { TextButton({ apply(draft) }) { Text("应用") } }, dismissButton = { TextButton(dismiss) { Text("取消") } })
}
