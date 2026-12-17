package io.github.jackwener.dsh.feature.conversation

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.cos
import kotlin.math.roundToInt

@Composable
internal fun ReplyWidgetCard(widget: ReplyWidget, showTitle: Boolean = true) {
    val c = Dsh.colors
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(c.bgModule).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        if (showTitle || widget !is ReplyWidget.Form) Row(verticalAlignment = Alignment.CenterVertically) {
            if (showTitle) Text(widget.title, Modifier.weight(1f), color = c.labelPrimary, style = DshType.base16)
            else Spacer(Modifier.weight(1f))
            if (widget !is ReplyWidget.Form) IconBtn(R.drawable.dsw_copy_outline,
                { copyText(context, widget.plainText()) }, contentDescription = "复制卡片内容")
        }
        when (widget) {
            is ReplyWidget.Form -> InteractiveForm(widget)
            is ReplyWidget.Sources -> SourceList(widget.links)
            is ReplyWidget.Route -> PlaceList(widget.places)
            is ReplyWidget.Audio -> LocalAudioCard(widget)
        }
    }
}

@Composable
internal fun WidgetDraftButton(text: String, enabled: Boolean = true) {
    val composer = LocalImageDraft.current ?: return
    val context = LocalContext.current
    DButton("放入输入栏", {
        if (composer.text.lines().takeLast(text.lines().size).joinToString("\n") != text) {
            composer.text = listOf(composer.text,text).filter(String::isNotBlank).joinToString("\n\n")
        }
        composer.focusRequest++
        Toast.makeText(context, "已放入输入栏", Toast.LENGTH_SHORT).show()
    }, enabled = enabled && composer.editing == null, size = BtnSize.Sm)
}

@Composable
private fun InteractiveForm(form: ReplyWidget.Form) {
    val c = Dsh.colors
    val context = LocalContext.current
    val identity = remember(form) { form.steps to form.formula }
    var page by rememberSaveable(identity) { mutableIntStateOf(0) }
    var values by rememberSaveable(identity) { mutableStateOf(ArrayList(form.initial)) }
    if (page !in form.steps.indices || values.size != form.fields.size) {
        LaunchedEffect(identity) { page = 0; values = ArrayList(form.initial) }
        return
    }
    val step = form.steps[page]
    val start = form.steps.take(page).sumOf { it.fields.size }
    val ready = step.fields.indices.all { step.fields[it].valid(values[start + it]) }
    val allReady = form.fields.indices.all { form.fields[it].valid(values[it]) }
    val result = form.compute(values)
    val complete = allReady && (form.formula == null || result != null)
    if (form.formula != null) {
        Column(Modifier.fillMaxWidth().background(c.selectedFill,Radius.md).padding(10.dp)) {
            Text(form.resultLabel, color = c.labelSecondary, style = DshType.xs13)
            Text(result ?: if (ready) "请检查除数或计算范围" else "请填写有效数值", color = c.selectionAccent,
                style = DshType.base16, fontSize = if (result != null) 22.sp else 15.sp)
        }
    } else if (form.steps.size > 1) {
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            form.steps.indices.forEach { i ->
                Spacer(Modifier.weight(1f).height(4.dp).background(if (i <= page) c.selectionAccent else c.bgLayer3,CircleShape))
            }
        }
        Text("${page+1} / ${form.steps.size}   ${step.title}", color = c.selectionAccent, style = DshType.s14m)
    }
    step.fields.forEachIndexed { i, field ->
        key(field.id) {
            WidgetInput(field,values[start+i], form.fields.take(start+i).count { it.kind == "slider" }) { value -> values = ArrayList(values).also { it[start+i] = value } }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (page > 0) DButton("上一步", { page-- }, size = BtnSize.Sm, variant = BtnVariant.Ghost)
        else DButton("重置", { values = ArrayList(form.initial) }, size = BtnSize.Sm, variant = BtnVariant.Ghost,
            enabled = values != form.initial)
        Spacer(Modifier.weight(1f))
        if (page < form.steps.lastIndex) DButton("下一步", { page++ }, enabled = ready, size = BtnSize.Sm)
        else {
            IconBtn(R.drawable.dsw_copy_outline,{ copyText(context,form.summary(values)) },
                contentDescription = "复制当前结果", enabled = complete)
            WidgetDraftButton(form.summary(values), complete)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun WidgetInput(field: WidgetField, value: String, sliderIndex: Int, update: (String) -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    val palette = remember(c.isDark) {
        if (c.isDark) listOf(Color(0xFF91B6FF), Color(0xFF57D9BE), Color(0xFFC3A4FF), Color(0xFFFFB477), Color(0xFFFF94B5))
        else listOf(Color(0xFF3165D6), Color(0xFF00806F), Color(0xFF7952C6), Color(0xFFB45513), Color(0xFFBB406C))
    }
    val accent = palette[sliderIndex % palette.size]
    val label = field.label + (if (!field.required) "（选填）" else "")
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, Modifier.weight(1f), style = DshType.s14m, color = c.labelPrimary)
        when (field.kind) {
            "slider" -> Text(value + field.unit,color = accent,style = DshType.base16)
            "date", "time" -> DButton(value.ifBlank { if (field.kind == "date") "选择日期" else "选择时间" }, {
                if (field.kind == "date") {
                    val date = if (value.isBlank()) LocalDate.now() else LocalDate.parse(value)
                    DatePickerDialog(context, { _,y,m,d -> update(LocalDate.of(y,m+1,d).toString()) },
                        date.year,date.monthValue-1,date.dayOfMonth).show()
                } else {
                    val time = if (value.isBlank()) LocalTime.now() else LocalTime.parse(value)
                    TimePickerDialog(context, { _,h,m -> update(LocalTime.of(h,m).format(DateTimeFormatter.ofPattern("HH:mm"))) },
                        time.hour,time.minute,true).show()
                }
            }, variant = BtnVariant.Outline,size = BtnSize.Sm)
            "number" -> if (field.unit.isNotEmpty()) Text(field.unit,color = c.labelSecondary,style = DshType.xs13)
        }
    }
    when (field.kind) {
        "slider" -> ReplySlider(field.index(value).toFloat(), field.count, { update(field.at(it.roundToInt())) },
            Modifier.fillMaxWidth().semantics { contentDescription = label; stateDescription = value + field.unit }, accent)
        "text", "number" -> DInput(value,{ update(it.take(if (field.kind == "number") 20 else 240)) },
            Modifier.fillMaxWidth().semantics { contentDescription = label },placeholder = "填写${field.label}",
            keyboardType = if (field.kind == "number") KeyboardType.Decimal else KeyboardType.Text,
            isError = value.isNotBlank() && !field.valid(value))
        "single", "multi" -> FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val chosen = value.split('\n')
            field.options.forEach { option ->
                val checked = option in chosen
                Box(Modifier.clip(Radius.md).background(if (checked) c.selectionAccent else c.bgLayer2)
                    .semantics { selected = checked }.clickable(role = if (field.kind == "single") Role.RadioButton else Role.Checkbox) {
                        if (field.kind == "single") update(if (checked && !field.required) "" else option)
                        else update(field.options.filter { (it in chosen) xor (it == option) }.joinToString("\n"))
                    }.heightIn(min = 42.dp).padding(horizontal = 12.dp,vertical = 8.dp), contentAlignment = Alignment.Center) {
                    Text(if (checked) "✓ $option" else option, color = if (checked) c.onSelectionAccent else c.labelPrimary, style = DshType.s14m)
                }
            }
        }
    }
}

@Composable
private fun SourceList(links: List<WidgetLink>) {
    val handler = LocalUriHandler.current
    val context = LocalContext.current
    val c = Dsh.colors
    links.forEachIndexed { i, link ->
        Column(Modifier.fillMaxWidth().clip(Radius.md).clickable(role = Role.Button, onClickLabel = "打开网页") {
            runCatching { handler.openUri(link.url) }.onFailure { Toast.makeText(context,"暂时无法打开该网页",Toast.LENGTH_SHORT).show() }
        }.padding(vertical = 6.dp),verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("${i+1}   ${link.host}  ↗",style = DshType.xs13m,color = c.selectionAccent)
            Text(link.label,style = DshType.base16,color = c.labelPrimary)
            if (link.detail.isNotBlank()) Text(link.detail,style = DshType.s14,color = c.labelSecondary)
        }
    }
}

@Composable
private fun PlaceList(places: List<WidgetPlace>) {
    val c = Dsh.colors
    val context = LocalContext.current
    var active by rememberSaveable(places) { mutableIntStateOf(0) }
    if (places.size > 1 && places.all { it.lat != null }) {
        val points = remember(places) {
            val scale = cos(Math.toRadians(places.map { it.lat!! }.average()))
            val coords = places.map { (it.lon!! * scale) to -it.lat!! }
            val cx = (coords.maxOf { it.first } + coords.minOf { it.first }) / 2
            val cy = (coords.maxOf { it.second } + coords.minOf { it.second }) / 2
            val span = maxOf((coords.maxOf { it.first }-cx) * 2, (coords.maxOf { it.second }-cy) * 4, .000001)
            coords.map { Offset(((it.first-cx)/span).toFloat(), ((it.second-cy)/span).toFloat()) }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(2.3f).background(c.bgLayer2,Radius.md)) {
            val scale = minOf(maxWidth - 48.dp, (maxHeight - 44.dp) * 2).coerceAtLeast(1.dp)
            Canvas(Modifier.matchParentSize()) {
                points.zipWithNext().forEach { (a,b) ->
                    drawLine(c.selectionAccent.copy(alpha = .62f),center+a*scale.toPx(),center+b*scale.toPx(),3.dp.toPx(), StrokeCap.Round)
                }
            }
            points.forEachIndexed { i,p ->
                Box(Modifier.align(Alignment.Center).offset(scale*p.x,scale*p.y).size(42.dp).clip(CircleShape)
                    .clickable(onClickLabel = places[i].label) { active = i },contentAlignment = Alignment.Center) {
                    Text("${i+1}", Modifier.background(if (i==active) c.selectionAccent else c.bgModule,CircleShape).padding(8.dp),
                        color = if (i==active) c.onSelectionAccent else c.selectionAccent,style = DshType.s14m)
                }
            }
            Text("位置示意",Modifier.align(Alignment.BottomStart).padding(6.dp),style = DshType.xxs12,color = c.labelSecondary)
        }
    }
    places.forEachIndexed { i, place ->
        Row(Modifier.fillMaxWidth().clip(Radius.md).background(if (active == i) c.selectedFill else c.bgModule)
            .clickable { active = i }.padding(start=9.dp, end=4.dp,top=6.dp,bottom=6.dp),verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${i+1}   ${place.label}",color = c.labelPrimary,style = DshType.s14m)
                if (place.detail.isNotBlank()) Text(place.detail,style = DshType.xs13,color = c.labelSecondary)
            }
            DButton("地图 ↗",{
                val location = if (place.lat == null) "0,0" else "${place.lat},${place.lon}"
                val query = if (place.lat == null) place.label else "$location(${place.label})"
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("geo:$location?q=${Uri.encode(query)}"))) }
                    .onFailure { Toast.makeText(context,"未找到可用的地图应用",Toast.LENGTH_SHORT).show() }
            },variant = BtnVariant.Ghost,size = BtnSize.Sm)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReplySlider(value: Float, count: Int, change: (Float) -> Unit, modifier: Modifier, accent: Color = Dsh.colors.selectionAccent, finished: (() -> Unit)? = null) {
    val c = Dsh.colors
    Slider(value, change, modifier.height(40.dp), onValueChangeFinished = finished,
        valueRange = 0f..count.toFloat(), steps = if (count <= 20) count - 1 else 0,
        thumb = { Box(Modifier.size(26.dp).background(androidx.compose.ui.graphics.Color.White, CircleShape)
            .border(1.dp, c.borderL2, CircleShape)) },
        track = { state ->
            Canvas(Modifier.fillMaxWidth().height(18.dp)) {
                fun point(f: Float) = Offset(size.width * (if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) 1f-f else f), center.y)
                val fraction = (state.value / count).coerceIn(0f, 1f)
                drawLine(accent.copy(alpha = .15f), point(0f), point(1f), size.height, StrokeCap.Round)
                if (fraction > 0) drawLine(accent, point(0f), point(fraction), size.height, StrokeCap.Round)
                if (count <= 10) for (i in 0..count) {
                    val f = i.toFloat() / count
                    drawCircle(if (f <= fraction) androidx.compose.ui.graphics.Color.White.copy(alpha=.65f) else c.labelTertiary, 2.dp.toPx(), point(f))
                }
            }
        })
}
