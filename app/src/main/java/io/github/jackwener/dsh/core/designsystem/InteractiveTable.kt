package io.github.jackwener.dsh.core.designsystem

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R

private const val pageSize = 8

@Composable
private fun TableAction(icon: Int, label: String, enabled: Boolean = true, action: () -> Unit) {
    Box(Modifier.size(40.dp).clip(Radius.md).clickable(enabled = enabled, onClick = action),
        contentAlignment = Alignment.Center) {
        DIcon(icon, size = 17.dp, tint = if (enabled) Dsh.colors.labelSecondary else Dsh.colors.labelDimmed,
            contentDescription = label)
    }
}

@Composable
internal fun InteractiveTable(data: TableData, render: @Composable (Int, Int, Boolean) -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    val headings = data.headings
    var sort by rememberSaveable(headings) { mutableIntStateOf(-1) }
    var descending by rememberSaveable(headings) { mutableStateOf(false) }
    var filter by rememberSaveable(headings) { mutableStateOf(false) }
    var query by rememberSaveable(headings) { mutableStateOf("") }
    var field by rememberSaveable(headings) { mutableIntStateOf(-1) }
    var page by rememberSaveable(headings) { mutableIntStateOf(0) }
    var detail by remember(data) { mutableIntStateOf(-1) }
    var actions by remember(data) { mutableStateOf<Pair<Int, Int>?>(null) }
    val indices = remember(data, query, field, sort, descending) { data.results(query, field, sort, descending) }
    val last = (indices.size - 1).coerceAtLeast(0) / pageSize
    val current = page.coerceIn(0, last)
    val small = indices.size <= 40 && indices.size * headings.size <= 240
    val visible = if (small) indices else indices.drop(current * pageSize).take(pageSize)
    val vertical = rememberScrollState()
    LaunchedEffect(current, indices) { vertical.scrollTo(0) }
    val scroll = rememberScrollState()
    fun copy(text: String) { copyText(context, text) }
    fun toggleFilter() {
        filter = !filter
        if (!filter) { query = ""; field = -1; page = 0 }
    }
    DisableSelection {
        Column(Modifier.fillMaxWidth()) {
            if (filter) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DInput(query, { query = it.take(128); page = 0 }, Modifier.weight(1f), "搜索表格")
                    DButton("收起", ::toggleFilter, variant = BtnVariant.Ghost, size = BtnSize.Sm)
                }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (i in -1..headings.lastIndex) {
                        val active = i == field
                        Text(headings.getOrNull(i) ?: "全部列", Modifier.clip(Radius.md)
                            .then(if (active) Modifier.background(c.selectedFill) else Modifier)
                            .clickable { field = i; page = 0 }.padding(horizontal = 10.dp, vertical = 7.dp),
                            color = if (active) c.selectedInk else c.labelSecondary, style = DshType.xs13m)
                    }
                }
            }
            TableGrid(visible.size + 1, headings.size, scroll = scroll,
                modifier = Modifier.then(if (small) Modifier.heightIn(max = 480.dp) else Modifier.height(420.dp)).verticalScroll(vertical),
                pageStart = if (small) current * pageSize else 0, pageLength = pageSize, fixedWidths = !small) { r, col ->
                val source = if (r == 0) -1 else visible[r - 1]
                val numeric = data.numeric(col)
                val active = sort == col
                val click = Modifier.combinedClickable(onClickLabel = if (r == 0) "排序" else "查看整行",
                    onLongClickLabel = "复制选项", onLongClick = { actions = source to col }, onClick = {
                        if (r == 0) {
                            val reset = active && descending
                            descending = active && !descending
                            sort = if (reset) -1 else col
                            page = 0
                        } else detail = source
                    })
                Row(Modifier.fillMaxSize().then(click).padding(horizontal = 5.dp, vertical = 8.dp),
                    horizontalArrangement = if (numeric) Arrangement.End else Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f, fill = false)) { render(source + 1, col, numeric) }
                    if (r == 0) {
                        val icon = if (!active) R.drawable.dsw_chevrons_up_down_outline else if (descending)
                            R.drawable.dsw_chevron_down_outline else R.drawable.dsw_chevron_up_outline
                        DIcon(icon, Modifier.padding(start = 3.dp).semantics {
                            stateDescription = if (!active) "未排序" else if (descending) "降序" else "升序"
                        }, size = 12.dp, tint = if (active) c.selectionAccent else c.labelTertiary)
                    }
                }
            }
            if (indices.isEmpty()) Text("没有匹配的记录", Modifier.padding(vertical = 10.dp), style = DshType.s14, color = c.labelSecondary)
            if (data.rows.size > 4 || filter || scroll.maxValue > 0) {
                HDivider()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (query.isBlank()) "${indices.size} 行" else "${indices.size} / ${data.rows.size} 行",
                        Modifier.weight(1f), style = DshType.xxs12, color = c.labelSecondary)
                    if (last > 0) {
                        TableAction(R.drawable.dsw_chevron_left_outline, "上一页", current > 0) { page = current - 1 }
                        Text("${current + 1} / ${last + 1}", style = DshType.xs13m, color = c.labelPrimary)
                        TableAction(R.drawable.dsw_chevron_right_outline, "下一页", current < last) { page = current + 1 }
                    }
                    if (!filter) TableAction(R.drawable.dsw_search_outline, "搜索和筛选", action = ::toggleFilter)
                    TableAction(R.drawable.dsw_copy_outline, "复制表格") { copy(data.tsv(indices)) }
                }
            }
        }
    }
    actions?.let { (row, col) ->
        DDialog({ actions = null }, "表格操作", buttons = {
            DButton("取消", { actions = null }, variant = BtnVariant.Ghost)
        }) {
            fun finish(text: String) { copy(text); actions = null }
            MenuItem("复制单元格", { finish(data.rows.getOrNull(row)?.get(col) ?: headings[col]) })
            MenuItem("复制整行", { finish((data.rows.getOrNull(row) ?: headings).joinToString("\t")) })
            MenuItem("复制整表", { finish(data.tsv(data.rows.indices.toList())) })
            if (!filter) MenuItem("搜索和筛选", { filter = true; actions = null })
        }
    }
    data.rows.getOrNull(detail)?.let { row ->
        DDialog({ detail = -1 }, "行详情", buttons = {
            DButton("复制整行", { copy(row.joinToString("\t")) }, variant = BtnVariant.Ghost)
            DButton("完成", { detail = -1 })
        }) {
            headings.forEachIndexed { i, title ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(title, style = DshType.xxs12, color = c.labelSecondary)
                        Text(row[i].ifBlank { "—" }, style = DshType.s14m, color = c.labelPrimary)
                    }
                    TableAction(R.drawable.dsw_copy_outline, "复制$title") { copy(row[i]) }
                }
            }
        }
    }
}
