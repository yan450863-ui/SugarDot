package io.github.jackwener.dsh.feature.settings

import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [36])
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.LEGACY)
@Suppress("DEPRECATION") @org.robolectric.annotation.SQLiteMode(org.robolectric.annotation.SQLiteMode.Mode.LEGACY)
class UsageReportTest {
    @Test fun dailyCalendarGroupsModelsAndPagesWithoutOverlapping() {
        val today = LocalDate.of(2026, 1, 1)
        val current = CalendarRange(today, 0)
        assertEquals(today, current.end)
        assertEquals(current.start.minusDays(1), CalendarRange(today, 1).end)
        assertEquals(1, current.start.dayOfWeek.value)
        val result = current.aggregate(JSONObject("""{"rate":7,"points":[
            {"bucket":"2026-01-01","model":"A","input":12,"output":3,"calls":1},
            {"bucket":"2026-01-01","model":"B","input":5,"output":4,"calls":2}]}"""))
        assertEquals(24L, result.getValue(today).tokens)
        assertEquals(3L, result.getValue(today).calls)
        assertEquals(listOf(0,1,2,3,4), listOf(null,1.0,30.0,50.0,100.0).map { usageLevel(it, 100.0) })
    }

    private fun range(p: UsagePeriod, offset: Int = 0) = UsageRange(p, offset, LocalDate.of(2024, 3, 10), ZoneId.of("America/New_York"))
    @Test fun calendarPeriods() {
        val day = range(UsagePeriod.Day)
        assertEquals(23 * 3600L, day.until - day.since!!)
        assertEquals("23", day.buckets(emptySet()).last().key)
        assertEquals("10:00 – 11:00", day.buckets(emptySet())[10].label)
        assertEquals("3月4日 · 周一", range(UsagePeriod.Week).buckets(emptySet()).first().label)
        assertEquals("2024-03-04", range(UsagePeriod.Week).buckets(emptySet()).first().key)
        assertEquals(29, range(UsagePeriod.Month, -1).buckets(emptySet()).size)
        assertEquals(4, range(UsagePeriod.All).buckets(setOf("2023-12")).size)
    }
    @Test fun selectedHourAndTotalUseCompactTokens() {
        val report = UsageReport.parse(JSONObject("""{"rate":7,"points":[
            {"bucket":"10","input":688290,"output":1400,"calls":2},
            {"bucket":"11","input":1400000,"calls":1}]}"""), range(UsagePeriod.Day))
        val hour = report.split(UsageGroup.All).single().points[10]!!
        assertEquals("689.7K", hour.amount(UsageMetric.Tokens))
        assertEquals("688.3K", compactUsage(hour.input))
        assertEquals("2.09M", report.total.amount(UsageMetric.Tokens))
        assertEquals("2.12B", compactUsage(2_120_000_000L))
    }
    @Test fun weightedTotals() {
        val one = UsageNumbers(input=300, output=100, read=70, cacheInput=200, timed=1, ttft=200, decodeMs=1000, decodeOut=100, cost=.05)
        val two = UsageNumbers(input=500, output=500, read=90, cacheInput=200, timed=2, ttft=1300, decodeMs=9000, decodeOut=500, unpriced=1)
        val n = one + two
        assertEquals(1400L,n.tokens)
        assertEquals(.4,n.hit!!,1e-6)
        assertEquals(.5,n.value(UsageMetric.Latency)!!,1e-6)
        assertEquals(60.0,n.value(UsageMetric.Speed)!!,1e-6)
        assertEquals(.05,n.cost!!,1e-6)
        assertEquals(1L,n.unpriced)
        assertNull(n.value(UsageMetric.Traffic))
    }
    @Test fun unknownIsNotZero() {
        val n = UsageNumbers(calls=1,failed=1) + UsageNumbers()
        assertEquals(1.0,n.value(UsageMetric.Calls)!!,0.0)
        for (m in UsageMetric.entries - UsageMetric.Calls) assertNull(n.value(m))
        assertEquals("—",usageAmount(UsageMetric.Cost,null))
        assertEquals("¥0.000",usageAmount(UsageMetric.Cost,0.0))
        assertEquals("1.5 MB",usageAmount(UsageMetric.Traffic,1500000.0))
        assertEquals("1.2M",compactUsage(1200000.0))
    }
    @Test fun groupsAndGaps() {
        val report = UsageReport.parse(JSONObject("""{"rate":7.1,"points":[
          {"bucket":"01","agent":"phone","model":"A","provider":"one","input":100,"output":5,"calls":1,"priced":1,"usd":0.1},
          {"bucket":"01","agent":"phone","model":"A","provider":"two","input":180,"output":15,"calls":2,"unpriced":2},
          {"bucket":"02","agent":"other","model":"B","provider":"two","input":null,"output":null,"calls":1,"failed":1}
        ]}"""),range(UsagePeriod.Day))
        assertEquals(3, report.split(UsageGroup.Pairing).size)
        assertEquals(2, report.split(UsageGroup.Provider).size)
        val overall = report.split(UsageGroup.All).single()
        assertEquals(report.total, overall.total)
        assertNull(overall.points[0])
        assertEquals(3L, overall.points[1]?.calls)
        assertEquals(1L, overall.points[2]?.failed)
        assertNull(overall.points[2]?.tokens)
        val first = report.split(UsageGroup.Model).first()
        assertEquals("A",first.name)
        assertEquals(300L,first.points[1]?.tokens)
        assertNull(first.points[2])
        assertEquals(.71,report.total.cost!!,1e-6)
        for (group in UsageGroup.entries) assertEquals(4L,report.split(group).sumOf { it.total.calls })
    }
    @Test fun allFirstCombinesModelsAndProvidersBeforeAveraging() {
        assertEquals(listOf("全部", "模型", "模型 · 供应商", "供应商", "功能"), UsageGroup.entries.map { it.title })
        val report = UsageReport.parse(JSONObject("""{"rate":7.1,"points":[
          {"bucket":"05","model":"A","feature":"vision","provider":"one","calls":1,"decodeOut":100,"decodeMs":1000,"timed":1,"ttft":200},
          {"bucket":"05","model":"B","provider":"two","calls":2,"decodeOut":500,"decodeMs":9000,"timed":2,"ttft":1300}
        ]}"""), range(UsagePeriod.Day))
        assertEquals(setOf("图像识别", "对话及未分类"), report.split(UsageGroup.Feature).map { it.name }.toSet())
        val combined = report.split(UsageGroup.entries.first()).single()
        assertEquals("全部", combined.name)
        assertEquals(60.0, combined.points[5]!!.value(UsageMetric.Speed)!!, 1e-6)
        assertEquals(.5, combined.points[5]!!.value(UsageMetric.Latency)!!, 1e-6)
        assertEquals(2, report.split(UsageGroup.Model).size)
        assertEquals(2, report.split(UsageGroup.Provider).size)
    }
    @Test fun graphScale() {
        for (v in listOf(0.0,.000001,.0000011,1.0,5.1,1000.0,1e12)) assertTrue(usageCeiling(v) >= v)
    }
    @Test fun chartSelectsTheTappedBucketEvenWhenItIsEmpty() {
        assertEquals(0, usageBucketAt(10f, 10f, 240f, 24, 8))
        assertEquals(5, usageBucketAt(65f, 10f, 240f, 24, 8))
        assertEquals(8, usageBucketAt(245f, 10f, 240f, 24, 8))
        assertNull(usageBucketAt(9.9f, 10f, 240f, 24, 8))
        assertNull(usageBucketAt(251f, 10f, 240f, 24, 8))
    }
}
