package io.github.jackwener.dsh.feature.settings

import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class UsagePeriod(val title: String, val bucket: String) {
    Day("今日", "hour"), Week("本周", "day"), Month("本月", "day"), All("全部", "month")
}
internal enum class UsageMetric(val title: String, val heading: String, val average: Boolean = false) {
    Tokens("Token", "Token 总量"), Cost("费用", "预估费用"), Calls("请求", "请求总数"),
    Speed("速度", "平均生成速度", true), Latency("首字耗时", "平均首字耗时", true), Traffic("流量", "总流量")
}
internal enum class UsageGroup(val title: String) { All("全部"), Model("模型"), Pairing("模型 · 供应商"), Provider("供应商"), Feature("功能") }

internal data class UsageRange(val period: UsagePeriod, val offset: Int, val today: LocalDate, val zone: ZoneId) {
    private val start = when (period) {
        UsagePeriod.Day -> today.plusDays(offset.toLong())
        UsagePeriod.Week -> today.minusDays(today.dayOfWeek.value - 1L).plusWeeks(offset.toLong())
        UsagePeriod.Month -> today.withDayOfMonth(1).plusMonths(offset.toLong())
        UsagePeriod.All -> null
    }
    private val end = when (period) {
        UsagePeriod.Day -> start!!.plusDays(1)
        UsagePeriod.Week -> start!!.plusWeeks(1)
        UsagePeriod.Month -> start!!.plusMonths(1)
        UsagePeriod.All -> today.plusDays(1)
    }
    fun lastSelectable(hour: Int, count: Int): Int = if (offset != 0) count - 1 else when (period) {
        UsagePeriod.Day -> hour
        UsagePeriod.Week -> today.dayOfWeek.value - 1
        UsagePeriod.Month -> today.dayOfMonth - 1
        UsagePeriod.All -> count - 1
    }
    val since = start?.atStartOfDay(zone)?.toEpochSecond()
    val until = end.atStartOfDay(zone).toEpochSecond()
    private fun date(d: LocalDate) = d.format(DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.CHINA))
    val label = when (period) {
        UsagePeriod.Day -> date(start!!)
        UsagePeriod.Week -> date(start!!) + " – " + date(end.minusDays(1)).substringAfter("年")
        UsagePeriod.Month -> "${start!!.year}年${start.monthValue}月"
        UsagePeriod.All -> "全部记录"
    }
    fun buckets(keys: Set<String>): List<UsageBucket> = when (period) {
        UsagePeriod.Day -> List(24) {
            val hour = it.toString().padStart(2, '0')
            val next = (it + 1).toString().padStart(2, '0')
            UsageBucket(hour, "$hour:00", "$hour:00 – $next:00")
        }
        UsagePeriod.Week, UsagePeriod.Month -> List(if (period == UsagePeriod.Week) 7 else start!!.lengthOfMonth()) {
            val day = start!!.plusDays(it.toLong())
            val tick = if (period == UsagePeriod.Week) "周${"一二三四五六日"[it]}" else "${it + 1}日"
            val date = "${day.monthValue}月${day.dayOfMonth}日"
            UsageBucket(day.toString(), tick, if (period == UsagePeriod.Week) "$date · $tick" else date)
        }
        UsagePeriod.All -> {
            val last = YearMonth.from(today)
            val first = keys.minOrNull()?.let { YearMonth.parse(it) } ?: last
            generateSequence(first) { it.plusMonths(1) }.takeWhile { it <= last }.map {
                UsageBucket(it.toString(), if (first.year == last.year) "${it.monthValue}月" else it.toString().takeLast(5), "${it.year}年${it.monthValue}月")
            }.toList()
        }
    }
}
internal data class UsageBucket(val key: String, val tick: String, val label: String)

internal data class UsageNumbers(
    val input: Long? = null, val output: Long? = null, val read: Long? = null, val write: Long? = null,
    val cacheInput: Long = 0, val calls: Long = 0, val failed: Long = 0, val canceled: Long = 0,
    val bytes: Long = 0, val timed: Long = 0, val ttft: Long = 0, val decodeOut: Long = 0, val decodeMs: Long = 0,
    val decodeN: Long = 0, val cost: Double? = null, val unpriced: Long = 0, val partial: Boolean = false,
) {
    private fun merge(a: Long?, b: Long?) = if (a == null && b == null) null else (a ?: 0) + (b ?: 0)
    operator fun plus(b: UsageNumbers) = UsageNumbers(
        merge(input, b.input), merge(output, b.output), merge(read, b.read), merge(write, b.write),
        cacheInput + b.cacheInput, calls + b.calls, failed + b.failed, canceled + b.canceled, bytes + b.bytes,
        timed + b.timed, ttft + b.ttft, decodeOut + b.decodeOut, decodeMs + b.decodeMs, decodeN + b.decodeN,
        if (cost == null && b.cost == null) null else (cost ?: 0.0) + (b.cost ?: 0.0), unpriced + b.unpriced, partial || b.partial,
    )
    val tokens get() = merge(input, output)
    val hit get() = read?.takeIf { cacheInput > 0 }?.let { it.toDouble() / cacheInput }
    fun value(metric: UsageMetric): Double? = when (metric) {
        UsageMetric.Tokens -> tokens?.toDouble()
        UsageMetric.Cost -> cost
        UsageMetric.Calls -> calls.toDouble()
        UsageMetric.Speed -> if (decodeMs > 0) decodeOut * 1000.0 / decodeMs else null
        UsageMetric.Latency -> if (timed > 0) ttft / (timed * 1000.0) else null
        UsageMetric.Traffic -> bytes.takeIf { it > 0 }?.toDouble()
    }
}
internal data class UsageSeries(val name: String, val points: List<UsageNumbers?>, val total: UsageNumbers, val index: Int)
internal data class UsagePoint(val key: String, val model: String, val provider: String, val data: UsageNumbers, val feature: String = "")
internal data class UsageReport(val buckets: List<UsageBucket>, val points: List<UsagePoint>, val rate: Double, val fallback: Boolean) {
    val total = points.fold(UsageNumbers()) { n, p -> n + p.data }
    fun split(by: UsageGroup): List<UsageSeries> {
        val index = buckets.mapIndexed { i, b -> b.key to i }.toMap()
        val groups = points.groupBy { when (by) {
            UsageGroup.All -> by.title
            UsageGroup.Model -> it.model
            UsageGroup.Pairing -> "${it.model} · ${it.provider}"
            UsageGroup.Provider -> it.provider
            UsageGroup.Feature -> when (it.feature) {
                "web_search" -> "联网搜索"
                "vision" -> "图像识别"
                "image" -> "图片生成"
                "video" -> "视频生成"
                "generate_content" -> "媒体生成"
                "routing" -> "路由"
                "compact" -> "上下文压缩"
                "embeddings" -> "向量化"
                "execute_tool" -> "工具调用"
                "" -> "对话及未分类"
                else -> it.feature
            }
        } }
        return groups.map { (name, rows) ->
            val values = MutableList<UsageNumbers?>(buckets.size) { null }
            for (row in rows) {
                val i = index.getValue(row.key)
                values[i] = values[i]?.plus(row.data) ?: row.data
            }
            val summary = if (by == UsageGroup.All) total else values.filterNotNull().fold(UsageNumbers(), UsageNumbers::plus)
            UsageSeries(name, values, summary, 0)
        }.sortedWith(compareByDescending<UsageSeries> { it.total.tokens }.thenByDescending { it.total.calls }.thenBy { it.name })
            .mapIndexed { i, s -> s.copy(index = i) }
    }
    companion object {
        fun parse(json: JSONObject, range: UsageRange): UsageReport = parse(json, range::buckets)

        fun parse(json: JSONObject, bucketsFor: (Set<String>) -> List<UsageBucket>): UsageReport {
            val rate = json.getDouble("rate").also { require(it.isFinite() && it > 0) }
            val rows = json.getJSONArray("points")
            val points = List(rows.length()) { i ->
                val r = rows.getJSONObject(i)
                fun counter(key: String) = if (r.isNull(key)) null else r.getLong(key)
                UsagePoint(r.getString("bucket"), r.optString("model").ifBlank { "未知模型" },
                    r.optString("provider").ifBlank { "未知供应商" },
                    UsageNumbers(counter("input"), counter("output"), counter("cacheRead"), counter("cacheWrite"),
                        r.optLong("cacheInput"), r.getLong("calls"), r.optLong("failed"), r.optLong("canceled"),
                        r.optLong("bytes"), r.optLong("timed"), r.optLong("ttft"), r.optLong("decodeOut"),
                        r.optLong("decodeMs"), r.optLong("decodeN"),
                        if (r.optLong("priced") > 0) r.optDouble("usd", 0.0) * rate else null,
                        r.optLong("unpriced"), r.optBoolean("partial")), r.optString("feature"))
            }
            val keys = points.mapTo(mutableSetOf()) { it.key }
            val buckets = bucketsFor(keys)
            require(buckets.map { it.key }.containsAll(keys))
            return UsageReport(buckets, points, rate, json.optBoolean("fallback"))
        }
    }
}
internal data class UsageState(val range: UsageRange? = null, val report: UsageReport? = null, val error: Int? = null)

internal data class CalendarRange(val today: LocalDate, val page: Int) {
    init { require(page >= 0) }
    val start = today.minusDays(today.dayOfWeek.value - 1L).minusWeeks(13L + page * 14L)
    val end = minOf(today, start.plusDays(97))
    fun aggregate(snapshot: JSONObject): Map<LocalDate, UsageNumbers> {
        val report = UsageReport.parse(snapshot) { keys -> keys.map { key ->
            require(LocalDate.parse(key) in start..end)
            UsageBucket(key, key, key)
        } }
        return report.points.groupingBy { LocalDate.parse(it.key) }.fold(UsageNumbers()) { total, item -> total + item.data }
    }
}

internal fun usageLevel(value: Double?, peak: Double): Int = when {
    value == null || value <= 0.0 || peak <= 0.0 -> 0
    value <= peak * .10 -> 1
    value <= peak * .35 -> 2
    value <= peak * .70 -> 3
    else -> 4
}
