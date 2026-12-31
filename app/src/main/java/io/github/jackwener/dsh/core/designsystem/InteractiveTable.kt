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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R

private const val pageSize = 8

@Composable
private fun TableAction(icon: Int, label: String, enabled: Boolean = true, action: () -> Unit) {
    Box(Modifier.size(48.dp).pressable(action, Radius.md, enabled),
        contentAlignment = Alignment.Center) {
        DIcon(icon, size = 17.dp, tint = if (enabled) Dsh.colors.labelSecondary else Dsh.colors.labelDimmed,
            contentDescription = label)
    }
}

@Composable
internal fun InteractiveTable(data: TableData, alwaysShowActions: Boolean = false, render: @Composable (Int, Int, Boolean) -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    val headings = data.headings
    var sort by rememberSaveable(headings) { mutableIntStateOf(-1) }
    var descending by rememberSaveable(headings) { mutableStateOf(false) }
    var filter by rememberSaveable(headings) { mutableStateOf(false) }
    var query by rememberSaveable(headings) { mutableStateOf("") }
    var field by rememberSaveable(headings) { mutableIntStateOf(-1) }
    var page by rememberSaveable(headings) { mutableIntStateOf(0) }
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
                    DInput(query, { query = it.take(128); page = 0 }, Modifier.weight(1f), stringResource(R.string.data_table_find))
                    DButton(stringResource(R.string.user_msg_collapse), ::toggleFilter, variant = BtnVariant.Ghost, size = BtnSize.Sm)
                }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (i in -1..headings.lastIndex) {
                        val active = i == field
                        Text(headings.getOrNull(i) ?: stringResource(R.string.data_table_all), Modifier.clip(Radius.md)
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
                val click = if (r != 0) Modifier else Modifier.clickable(onClickLabel = stringResource(R.string.data_table_sort)) {
                    val reset = active && descending
                    descending = active && !descending
                    sort = if (reset) -1 else col
                    page = 0
                }
                Row(Modifier.fillMaxSize().then(click).padding(horizontal = 5.dp, vertical = 8.dp),
                    horizontalArrangement = if (numeric) Arrangement.End else Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f, fill = false)) { render(source + 1, col, numeric) }
                    if (r == 0) {
                        val icon = if (!active) R.drawable.dsw_chevrons_up_down_outline else if (descending)
                            R.drawable.dsw_chevron_down_outline else R.drawable.dsw_chevron_up_outline
                        val order = stringResource(if (!active) R.string.data_table_unsorted else if (descending)
                            R.string.data_table_desc else R.string.data_table_asc)
                        DIcon(icon, Modifier.padding(start = 3.dp).semantics { stateDescription = order },
                            size = 12.dp, tint = if (active) c.selectionAccent else c.labelTertiary)
                    }
                }
            }
            if (indices.isEmpty()) Text(stringResource(R.string.data_table_empty), Modifier.padding(vertical = 10.dp), style = DshType.s14, color = c.labelSecondary)
            if (alwaysShowActions || data.rows.size > 4 || filter || scroll.maxValue > 0) {
                HDivider()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val count = if (query.isBlank()) indices.size.toString() else "${indices.size} / ${data.rows.size}"
                    Text(stringResource(R.string.data_table_rows, count),
                        Modifier.weight(1f), style = DshType.xxs12, color = c.labelSecondary)
                    if (last > 0) {
                        TableAction(R.drawable.dsw_chevron_left_outline, stringResource(R.string.data_chart_previous), current > 0) { page = current - 1 }
                        Text("${current + 1} / ${last + 1}", style = DshType.xs13m, color = c.labelPrimary)
                        TableAction(R.drawable.dsw_chevron_right_outline, stringResource(R.string.data_chart_next), current < last) { page = current + 1 }
                    }
                    if (!filter) TableAction(R.drawable.dsw_search_outline, stringResource(R.string.data_table_filter), action = ::toggleFilter)
                    TableAction(R.drawable.dsw_copy_outline, stringResource(R.string.data_table_copy)) { copy(data.tsv(indices)) }
                }
            }
        }
    }
}
