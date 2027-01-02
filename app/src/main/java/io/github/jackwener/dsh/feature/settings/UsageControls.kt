package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.designsystem.ChoiceStrip

@Composable
internal fun UsageTabs(labels: List<String>, selected: Int, weights: List<Float>? = null,
                       tabs: Boolean = false, choose: (Int) -> Unit) {
    val minWidth = ((weights?.sum() ?: labels.size.toFloat()) * maxOf(48f, 40f * LocalDensity.current.fontScale)).dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val strip = if (minWidth > maxWidth) Modifier.horizontalScroll(rememberScrollState()).width(minWidth) else Modifier.fillMaxWidth()
        ChoiceStrip(labels, selected, strip, tabs = tabs, compact = true, weights = weights,
            motion = io.github.jackwener.dsh.feature.conversation.rememberHomeMotion(), onSelect = choose)
    }
}

@Composable
internal fun UsageGroups(group: UsageGroup, select: (UsageGroup) -> Unit) {
    UsageTabs(UsageGroup.entries.map { it.title }, group.ordinal, weights = listOf(1f, 1f, 2.25f, 1.3f, 1f)) {
        select(UsageGroup.entries[it])
    }
}

@Composable
internal fun ChartChoice(lines: Boolean, onLines: (Boolean) -> Unit) {
    ChoiceStrip(listOf("柱状图", "折线图"), if (lines) 1 else 0, Modifier.width(96.dp), icon = { index, color ->
        UsageChartIcon(index, color)
    }) { onLines(it == 1) }
}
