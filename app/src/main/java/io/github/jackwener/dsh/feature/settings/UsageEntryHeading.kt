package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.designsystem.LocalDshColors

@Composable
internal fun ShareBar(fraction: Float, color: Color, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(3.dp)
    Box(modifier.fillMaxWidth().height(6.dp).clip(shape).background(LocalDshColors.current.bgLayer3)) {
        Spacer(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(color, shape))
    }
}

@Composable
internal fun UsageEntryHeading(series: UsageSeries, amount: String, fraction: Float, expanded: Boolean, style: TextStyle) {
    val paint = usageColor(series.index)
    val ink = LocalDshColors.current.labelPrimary
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(paint, RoundedCornerShape(3.dp)))
        Text(series.name, Modifier.weight(1f).padding(horizontal = 8.dp), color = ink, style = style,
            maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
        Text(amount, color = ink, style = style)
    }
    ShareBar(fraction, paint, Modifier.padding(start = 18.dp, top = 8.dp, bottom = 8.dp))
}
