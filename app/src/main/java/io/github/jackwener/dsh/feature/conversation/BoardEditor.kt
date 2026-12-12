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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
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

internal fun boardPhoto(context: android.content.Context, key: String) =
    java.io.File(context.noBackupFilesDir, "board-${UUID.nameUUIDFromBytes(key.toByteArray())}.jpg")

internal val LocalBoard = staticCompositionLocalOf<((String) -> Unit)?> { null }
private enum class Tool(val title: String) {
    Select("选择"), Pen("画笔"), Box("矩形"), Oval("椭圆"), Diamond("菱形"), Erase("橡皮擦"), Arrow("箭头"), Line("直线"), Label("文字"), Pan("平移")
}

internal fun boardPatch(id: String, original: CanvasRegion?, items: List<CanvasElement>): String = buildJsonObject {
    if (original != null) { put("region", id); put("revision", original.revision) }
    val before = original?.elements.orEmpty().associateBy { it.id }
    putJsonArray("elements") {
        items.filter { before[it.id] != it }.forEach { item ->
            val raw = Json.encodeToJsonElement(CanvasElement.serializer(), item).jsonObject.toMutableMap()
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
internal fun BoardEditor(session: String, id: String, original: CanvasRegion?, close: () -> Unit, share: suspend (String, android.graphics.Bitmap?) -> Boolean) {
    val colors = Dsh.colors
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("board-drafts", 0) }
    val key = "$session/$id/${original?.revision ?: 0}"
    var items by remember(key) { mutableStateOf(runCatching {
        Json.decodeFromString<List<CanvasElement>>(prefs.getString(key, null)!!).also { list -> require(list.size <= 64 && list.all { it.valid() }) }
    }.getOrNull() ?: original?.elements.orEmpty()) }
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
    val undo = remember(key) { mutableStateListOf<List<CanvasElement>>() }
    val redo = remember(key) { mutableStateListOf<List<CanvasElement>>() }
    var selected by remember { mutableStateOf<String?>(null) }
    var tool by remember { mutableStateOf(Tool.Select) }
    var styles by remember { mutableStateOf(false) }
    var color by remember { mutableStateOf("accent") }
    val palette = mapOf("default" to colors.labelPrimary, "accent" to colors.info, "success" to colors.success,
        "warning" to colors.warnLabel, "error" to colors.error, "muted" to colors.labelSecondary)
    var edit by remember { mutableStateOf<CanvasElement?>(null) }
    var pending by remember { mutableStateOf<CanvasElement?>(null) }
    fun save(next: List<CanvasElement>) {
        items = next
        prefs.edit().putString(key,Json.encodeToString(next)).apply()
    }
    fun commit(next: List<CanvasElement>) {
        if (next == items || next.size > 64 || next.any { !it.valid() }) return
        undo.add(items)
        if (undo.size > 48) undo.removeAt(0)
        redo.clear()
        save(next)
    }
    fun upsert(item: CanvasElement) = commit(if (items.any { it.id == item.id }) items.map { if (it.id == item.id) item else it } else items + item)
    fun erase(target: CanvasElement) {
        commit(items.filterNot { it.id == target.id || it.from == target.id || it.to == target.id })
        selected = null
    }
    val measurer = rememberTextMeasurer()
    val start = remember(key) { CanvasDrawing(original?.elements.orEmpty()).bounds }
    var zoom by remember(key) { mutableFloatStateOf(1f) }
    var pan by remember(key) { mutableStateOf(Offset.Zero) }
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(colors.bgBase).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(close) { Text("完成") }
                TextButton({ redo.add(items); save(undo.removeAt(undo.lastIndex)); selected = null }, enabled = undo.isNotEmpty()) { Text("撤销") }
                TextButton({ undo.add(items); save(redo.removeAt(redo.lastIndex)); selected = null }, enabled = redo.isNotEmpty()) { Text("重做") }
                Spacer(Modifier.weight(1f))
                Button({
                    val target = selected?.let { "，重点看对象 $it" }.orEmpty()
                    scope.launch {
                        saving = true
                        try {
                            val note = if (photo == null) "" else "底图在画布左上角，宽 480 单位，等比缩放。"
                            if (!share("${note}请用 canvas_update 合并这份画布编辑$target，保持对象 ID。若版本已变化请先核对差异。\n${boardPatch(id,original,items)}\n", photo)) android.widget.Toast.makeText(context,"图片未能加入，请检查附件数量",android.widget.Toast.LENGTH_SHORT).show()
                        } finally { saving = false }
                    }
                }, enabled = items.isNotEmpty() && !saving, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("交给 AI") }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds().background(colors.bgModule)) {
                val picture = remember(photo) { photo?.asImageBitmap() }
                val photoHeight = picture?.let { (480f * it.height / it.width).coerceIn(1f,4096f) } ?: 0f
                val frame = if (picture != null) Rect(0f,0f,480f,photoHeight) else start
                val scale = minOf(constraints.maxWidth / maxOf(512f,frame.width+32f), constraints.maxHeight / maxOf(480f,frame.height+32f)).coerceAtLeast(.01f) * zoom
                val center = Offset(constraints.maxWidth / 2f,constraints.maxHeight / 2f)
                val origin = center + pan - (if (picture == null && original == null && start.width == 64f) Offset(240f, maxOf(260f, center.y / scale.coerceAtLeast(.01f) * zoom - 12f)) else frame.center) * scale
                val preview = pending?.let { p -> items.filterNot { it.id == p.id } + p } ?: items
                val drawing = remember(preview) { CanvasDrawing(preview) }
                val input = if (tool == Tool.Pan) Modifier.pointerInput(key) {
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
                        if (tool == Tool.Select) selected = hit?.id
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
                                        Tool.Select -> if (hit != null && !hit.hasBox && hit.from == null) hit.copy(points = hit.points.map { (Offset(it.x,it.y) + delta).point() }) else hit?.takeIf { it.hasBox }?.copy(x = (hit.x+delta.x).coerceIn(0f,4096f-hit.width), y = (hit.y+delta.y).coerceIn(0f,4096f-hit.height))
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
                                if (tool == Tool.Erase && hit != null) erase(hit)
                                if (tool == Tool.Label && items.size < 64) edit = CanvasElement(uid,"text",x=first.x.coerceIn(0f,3916f),y=first.y.coerceIn(0f,4044f),width=180f,height=52f,color=color)
                                pending?.let { if (items.size < 64 || it.id == hit?.id) { upsert(it); selected = it.id } }
                            }
                            pending = null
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
                        preview.find { it.id == selected && it.hasBox }?.let {
                            drawRoundRect(colors.info,Offset(it.x-5,it.y-5),Size(it.width+10,it.height+10),CornerRadius(10f),Stroke(1.dp.toPx()/scale, pathEffect=PathEffect.dashPathEffect(floatArrayOf(6f,4f))))
                        }
                    }
                }
            }
            val active = items.find { it.id == selected }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton({ if (photo == null) pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    else { photoFile.delete(); photo=null } },enabled=!saving) { Text(if (photo==null) "底图" else "移除底图") }
                if (active != null) {
                    TextButton({ styles=true }) { Text("样式") }
                    TextButton({ edit=active }) { Text("改字") }
                    TextButton({ erase(active) }) { Text("删除",color=colors.error) }
                }
                TextButton({ zoom = (zoom / 1.25f).coerceAtLeast(.25f) }) { Text("−") }
                TextButton({ pan=Offset.Zero; zoom=1f }) { Text("${(zoom * 100).toInt()}%") }
                TextButton({ zoom = (zoom * 1.25f).coerceAtMost(6f) }) { Text("+") }
                Text("${items.size}/64",style=DshType.xs13,color=colors.labelSecondary)
            }
            if (styles && active != null) BoardStyleDialog(active, { styles = false }) { upsert(it); styles = false }
            Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),horizontalArrangement=Arrangement.SpaceEvenly) {
                palette.forEach { (name,tint) ->
                    Box(Modifier.size(44.dp).semantics { contentDescription = name }.clickable {
                        color=name; active?.let { upsert(it.copy(color=name)) }
                    },contentAlignment=Alignment.Center) {
                        val chosen = (active?.color ?: color) == name
                        if (chosen) Box(Modifier.size(29.dp).border(1.5.dp,tint,CircleShape))
                        Box(Modifier.size(21.dp).background(tint,CircleShape))
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(6.dp).background(colors.bgModule, CircleShape).horizontalScroll(rememberScrollState()).padding(4.dp)) {
                Tool.entries.forEach { option ->
                    val chosen = tool == option
                    val tint = if (chosen) colors.onSelectionAccent else colors.labelPrimary
                    Box(Modifier.size(46.dp).background(if (chosen) colors.selectionAccent else Color.Transparent,CircleShape)
                        .semantics { contentDescription=option.title }.clickable { tool=option;selected=null },contentAlignment=Alignment.Center) {
                        Canvas(Modifier.size(21.dp)) {
                            val u = size.width/24f
                            val stroke = Stroke(1.8f*u,cap=StrokeCap.Round,join=StrokeJoin.Round)
                            fun line(vararg xy: Int) {
                                val path = Path().apply { moveTo(xy[0]*u,xy[1]*u); for (i in 2 until xy.size step 2) lineTo(xy[i]*u,xy[i+1]*u) }
                                drawPath(path,tint,style=stroke)
                            }
                            when (option) {
                                Tool.Select -> line(4,3,21,10,14,13,18,20,15,22,11,15,6,20,4,3)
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
        edit?.let { element ->
            var label by remember(element) { mutableStateOf(element.text) }
            AlertDialog(onDismissRequest={edit=null},text={ OutlinedTextField(label,{ label=it.take(240) },label={ Text("文字") }) },
                confirmButton={ TextButton({ upsert(element.copy(text=label));edit=null },enabled=label.isNotBlank() || element.type!="text") { Text("确定") } },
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
            Slider(draft.opacity.toFloat(), { draft = draft.copy(opacity = it.toInt()) }, valueRange = 10f..100f)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("图层 ${draft.layer}", Modifier.weight(1f))
                TextButton({ draft = draft.copy(layer = draft.layer - 1) }, enabled = draft.layer > -1000) { Text("下移") }
                TextButton({ draft = draft.copy(layer = draft.layer + 1) }, enabled = draft.layer < 1000) { Text("上移") }
            }
        }
    }, confirmButton = { TextButton({ apply(draft) }) { Text("应用") } }, dismissButton = { TextButton(dismiss) { Text("取消") } })
}
