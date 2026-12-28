package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.designsystem.LocalReadingNight
import io.github.jackwener.dsh.core.designsystem.LocalDshColors
import io.github.jackwener.dsh.core.designsystem.DarkDsh
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Chevron
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshMarkdown
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.HDivider
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.ExpandBody
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.session.CanvasRegion
import io.github.jackwener.dsh.feature.sessiondetails.SvgPreview

// Keep the original Markdown heading (including its unit) and suppress only the redundant chart label.
internal fun ReplyPart.Data.afterHeading(previous: ReplyPart?): ReplyPart.Data =
    if (matchesHeading(previous, title, kind, unit)) copy(title = "") else this

private fun matchesHeading(previous: ReplyPart?, title: String, kind: String, unit: String = ""): Boolean {
    if (title.isBlank() || previous !is ReplyPart.Markdown) return false
    fun key(value: String): String {
        var text = value.trim().trimEnd('：', ':').trim().removeSurrounding("**").trim()
            .replace('（', '(').replace('）', ')').filterNot { it.isWhitespace() }.lowercase()
        if (unit.isNotBlank()) text = text.removeSuffix("(" + unit.trim().lowercase() + ")")
        return when (kind) {
            "trend" -> text.removeSuffix("趋势图").removeSuffix("趋势")
            "bars" -> text.removeSuffix("条形图")
            else -> text
        }
    }
    val last = previous.text.trimEnd().substringAfterLast('\n').trim()
        .replaceFirst(Regex("^#{1,6} +"), "")
    val label = key(title)
    return label.isNotEmpty() && key(last) == label
}

@Composable
private fun VisualDisclosure(title: String, expanded: Boolean, details: Boolean = false, toggle: () -> Unit) {
    val colors = Dsh.colors
    val action = stringResource(if (expanded) R.string.user_msg_collapse else R.string.user_msg_expand)
    Row(
        Modifier.fillMaxWidth().clip(Radius.md)
            .background(colors.bgModule.copy(alpha = if (details) .35f else .7f))
            .pressable(toggle, Radius.md, onClickLabel = action)
            .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        DIcon(if (details) R.drawable.dsw_code_outline else R.drawable.sugar_gallery,
            size = 17.dp, tint = colors.labelSecondary)
        Text(title, Modifier.weight(1f), maxLines = if (details) 3 else 1, overflow = TextOverflow.Ellipsis,
            style = if (details) DshType.xs13 else DshType.s14m,
            color = if (details) colors.labelSecondary else colors.labelPrimary)
        Chevron(open = expanded)
    }
}

@Composable
private fun ChartBody(data: ReplyPart.Data) {
    var query by rememberSaveable(data) { mutableStateOf("") }
    val filtered = if (query.isBlank()) data else data.copy(rows = data.rows.filter { it.label.contains(query.trim(), true) })
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (data.options.filter) androidx.compose.material3.OutlinedTextField(query, { query = it.take(80) },
            Modifier.fillMaxWidth(), placeholder = { Text("按名称筛选") }, singleLine = true)
        if (filtered.rows.isEmpty() || (data.kind == "trend" && filtered.rows.size < 2) ||
            (data.kind == "donut" && filtered.rows.none { it.number > 0 })) {
            Text("匹配数据不足", style = DshType.s14, color = Dsh.colors.labelSecondary)
        } else {
            val chart = filtered.copy(title = "")
            if (data.options.fullscreen && data.kind !in setOf("bars", "progress", "trend")) {
                ChartDetail(data.title, filtered::readableText) { InlineFigures(chart) }
            }
            androidx.compose.runtime.key(query) { InlineFigures(chart) }
        }
    }
}

@Composable
private fun VisualizationBlock(title: String?, content: @Composable () -> Unit) {
    if (title.isNullOrBlank()) { content(); return }
    val colors = Dsh.colors
    var expanded by rememberSaveable(title) { mutableStateOf(true) }
    Column(
        Modifier.fillMaxWidth().clip(Radius.lg)
            .background(colors.bgModule.copy(alpha = .52f))
            .border(Hairline, colors.borderL2, Radius.lg)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        title?.takeIf { it.isNotBlank() }?.let {
            Row(
                Modifier.fillMaxWidth().pressable({ expanded = !expanded }, Radius.md)
                    .heightIn(min = 48.dp).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(it, Modifier.weight(1f), style = DshType.s14m, color = colors.labelPrimary)
                Chevron(open = expanded)
            }
        }
        ExpandBody(expanded) { content() }
    }
}

@Composable
internal fun ReplyMarkdown(
    text: String, streaming: Boolean = false, canvas: Map<String, CanvasRegion> = emptyMap(),
    expandedRegion: String? = null, onCanvasToggle: (String) -> Unit = {}, offlinePreview: Boolean = false,
    turn: io.github.jackwener.dsh.core.session.Turn? = null, blockKey: String? = null,
) {
    val prefs = currentVisuals()
    val simple = prefs.mode == io.github.jackwener.dsh.core.data.VisualMode.Simple
    val raw = remember(text, streaming, prefs.mode) {
        replyParts(text, streaming, if (prefs.mode == io.github.jackwener.dsh.core.data.VisualMode.Rich) 6 else 3)
    }
    val photos = remember(raw) {
        raw.any { it is ReplyPart.Photo || it is ReplyPart.PhotoGallery ||
            (it is ReplyPart.Deferred && it.payload.contains("photo")) }
    }
    val parts = if (photos) {
        val device = androidx.compose.ui.platform.LocalContext.current
        val lowRam = remember(device) { device.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == true }
        val metered = lowRam || device.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered == true
        remember(raw, metered) { groupReplyPhotos(raw, if (metered) 6 else 12) }
    } else raw
    if (parts.isEmpty()) return
    val night = LocalReadingNight.current && !Dsh.colors.isDark
    val palette = if (night) DarkDsh else Dsh.colors
    androidx.compose.runtime.CompositionLocalProvider(LocalDshColors provides palette) {
    val surface = if (night) Modifier.clip(Radius.md).background(palette.bgBase).padding(10.dp) else Modifier
    Column(Modifier.fillMaxWidth().then(surface), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        parts.forEachIndexed { index, source ->
            val parsed = if (source is ReplyPart.Deferred) {
                var show by rememberSaveable(source.number, source.payload) { mutableStateOf(false) }
                val heading = remember(source) { source.heading() } ?: "图示 ${source.number}"
                VisualDisclosure(heading, show) { show = !show }
                if (!show) return@forEachIndexed
                remember(source) { resolveVisual(source.payload) }
            } else source
            val part = if (parsed is ReplyPart.Cards && parsed.source != null) {
                remember(parsed, turn, blockKey) { parsed.boundTo(turn, blockKey) ?: ReplyPart.Markdown("本条消息没有可核实的快照。") }
            } else parsed
            if ((simple && part !is ReplyPart.Markdown && part !is ReplyPart.Unrendered) ||
                ((!prefs.widgets || offlinePreview) && part is ReplyPart.Widget)) {
                val summary = part.readableText().trim()
                if (summary.isNotEmpty()) Text(summary, style = DshType.s14, color = Dsh.colors.labelPrimary)
                return@forEachIndexed
            }
            when (part) {
                is ReplyPart.Photo -> if (!offlinePreview && prefs.images && !streaming) NetworkPhoto(part)
                    else Text(cleanPhotoCaption(part.caption), style = DshType.s14, color = Dsh.colors.labelPrimary)
                is ReplyPart.PhotoGallery -> if (!offlinePreview && prefs.images && !streaming) NetworkPhotoGallery(part)
                    else Text(cleanPhotoCaption(part.fallback), style = DshType.s14, color = Dsh.colors.labelPrimary)
                is ReplyPart.Deferred -> Unit
                is ReplyPart.Graph -> KnowledgeCard(part.graph)
                is ReplyPart.Widget -> ReplyWidgetCard(part.widget, source !is ReplyPart.Deferred || source.heading() != part.widget.title)
                is ReplyPart.Trends -> TrendComparison(part)
                is ReplyPart.Unrendered -> {
                    var show by rememberSaveable(part.raw) { mutableStateOf(false) }
                    part.description?.let { Text(it, style = DshType.s14, color = Dsh.colors.labelSecondary) }
                    if (part.raw.isNotBlank()) {
                        VisualDisclosure(part.error, show, details = true) { show = !show }
                        if (show) io.github.jackwener.dsh.core.designsystem.CodeCard(part.raw, label = "原文")
                    } else Text(part.error, style = DshType.xs13, color = Dsh.colors.labelSecondary)
                }
                is ReplyPart.Markdown -> if (part.text.isNotBlank()) ReplyProse(part.text, offlinePreview)
                is ReplyPart.Data -> VisualizationBlock(if (source is ReplyPart.Deferred) null else part.afterHeading(parts.getOrNull(index - 1)).title) { ChartBody(part) }
                is ReplyPart.Matrix -> VisualizationBlock(part.title.takeUnless { source is ReplyPart.Deferred || matchesHeading(parts.getOrNull(index - 1), it, "matrix") }) { Column {
                    ChartDetail(part.title, part::readableText) { InlineMatrix(part, false) }
                    InlineMatrix(part, false)
                } }
                is ReplyPart.Visual -> ReplyVisualCard(part)
                is ReplyPart.Relationship -> ReplyRelationship(part)
                is ReplyPart.Cards -> DisplayCards(part)
                is ReplyPart.Html -> if (streaming || offlinePreview) Text(part.fallback, style = DshType.s14)
                    else InlineStylePreview(part)
                is ReplyPart.Drawing -> SvgPreview(part.svg, Modifier.heightIn(max = 180.dp), drawingFallback = part.fallback)
                is ReplyPart.Canvas -> {
                    val region = canvas[part.region]
                    if (region == null) Text(part.fallback, style = DshType.xs13, color = Dsh.colors.labelSecondary)
                    else Column {
                        ReplyCanvas(region, expandedRegion == part.region, onToggle = { onCanvasToggle(part.region) })
                        LocalBoard.current?.let { open ->
                            androidx.compose.material3.TextButton({ open(part.region) }, Modifier.align(Alignment.End)) { Text("编辑画布 ↗") }
                        }
                    }
                }
                ReplyPart.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
    }
}

@Composable
private fun ReplyRelationship(relationship: ReplyPart.Relationship) {
    val colors = Dsh.colors
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(colors.bgModule)
        .border(Hairline, colors.borderL2, Radius.lg).padding(10.dp)) {
        Text(relationship.root, Modifier.fillMaxWidth().clip(Radius.md).background(colors.info.copy(alpha = .12f))
            .padding(10.dp), style = DshType.s14m, color = colors.labelPrimary)
        relationship.targets.forEachIndexed { index, target ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Canvas(Modifier.width(26.dp).fillMaxHeight()) {
                    val middle = (size.height + 8.dp.toPx()) / 2
                    val rail = size.width / 3
                    val stroke = 1.5.dp.toPx()
                    val arrow = 4.dp.toPx()
                    val railEnd = if (index == relationship.targets.lastIndex) middle else size.height
                    drawLine(colors.info, Offset(rail, 0f), Offset(rail, railEnd), stroke)
                    drawLine(colors.info, Offset(rail, middle), Offset(size.width, middle), stroke)
                    drawLine(colors.info, Offset(size.width - arrow, middle - arrow), Offset(size.width, middle), stroke)
                    drawLine(colors.info, Offset(size.width - arrow, middle + arrow), Offset(size.width, middle), stroke)
                }
                VisualItemContent(target, Modifier.weight(1f).padding(top = 6.dp)
                    .clip(Radius.md).background(colors.bgBase).padding(10.dp))
            }
        }
    }
}

@Composable
private fun ReplyVisualCard(visual: ReplyPart.Visual) {
    val colors = Dsh.colors
    BoxWithConstraints(Modifier.fillMaxWidth().clip(Radius.lg)
        .background(colors.bgModule).border(Hairline, colors.borderL2, Radius.lg)) {
        val comparison = visual.kind == VisualKind.Comparison
        val sideBySide = comparison && visual.items.size == 2 && maxWidth >= 320.dp && LocalDensity.current.fontScale <= 1.25f
        if (sideBySide) {
            Row(Modifier.padding(7.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                visual.items.forEach { item ->
                    VisualItemContent(item, Modifier.weight(1f).clip(Radius.md).background(colors.bgBase).padding(9.dp))
                }
            }
        } else {
            Column {
                visual.items.forEachIndexed { index, item ->
                    if (index > 0) HDivider()
                    Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!comparison) Box(Modifier.size(20.dp).clip(CircleShape)
                            .background(colors.info.copy(alpha = if (colors.isDark) .21f else .13f)), contentAlignment = Alignment.Center) {
                            Text((index + 1).toString(), style = DshType.xxs12m, color = colors.labelPrimary)
                        }
                        VisualItemContent(item, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun VisualItemContent(item: VisualItem, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(item.title, style = DshType.s14m, color = Dsh.colors.labelPrimary)
        if (item.text.isNotBlank()) Text(item.text, style = DshType.xs13, color = Dsh.colors.labelSecondary)
    }
}
