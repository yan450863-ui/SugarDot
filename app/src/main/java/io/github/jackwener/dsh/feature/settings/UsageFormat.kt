package io.github.jackwener.dsh.feature.settings

import androidx.compose.ui.graphics.Color
import java.util.Locale

private val palette = listOf(Color(0xff3869eb),Color(0xff009d96),Color(0xff8758df),Color(0xffed9032),Color(0xffdf517c),Color(0xff4986a9))
internal fun usageColor(index: Int) = palette.getOrNull(index) ?: Color.hsl((index * 137.5f) % 360f, .62f, .46f)
internal fun usageNumber(value: Long?) = value?.let { String.format(Locale.US, "%,d", it) } ?: "—"
internal fun decimal(value: Double, places: Int = 2): String = String.format(Locale.US, "%.${places}f", value).trimEnd('0').trimEnd('.')
internal fun compactUsage(value: Long?) = value?.let { compactUsage(it.toDouble()) } ?: "—"
internal fun compactUsage(value: Double) = when {
    value >= 1e9 -> decimal(value / 1e9) + "B"
    value >= 1e6 -> decimal(value / 1e6) + "M"
    value >= 1e3 -> decimal(value / 1e3, 1) + "K"
    else -> decimal(value, 3)
}
internal fun UsageNumbers.amount(metric: UsageMetric) = usageAmount(metric, value(metric))
internal fun usageAmount(metric: UsageMetric, value: Double?): String {
    if (value == null) return "—"
    return when (metric) {
        UsageMetric.Tokens -> compactUsage(value)
        UsageMetric.Cost -> if (value > 0 && value < .001) "<¥0.001" else "¥" + String.format(Locale.US, if (value < 1) "%.3f" else "%.2f", value)
        UsageMetric.Calls -> usageNumber(value.toLong()) + " 次"
        UsageMetric.Speed -> decimal(value, 1) + " t/s"
        UsageMetric.Latency -> decimal(value, 3) + " 秒"
        UsageMetric.Traffic -> when {
            value >= 1e9 -> decimal(value / 1e9) + " GB"
            value >= 1e6 -> decimal(value / 1e6) + " MB"
            value >= 1e3 -> decimal(value / 1e3) + " KB"
            else -> "${value.toLong()} B"
        }
    }
}
