package io.github.jackwener.dsh.core.designsystem

import org.junit.Assert.*
import org.junit.Test

class TableDataTest {
    private val data = TableData(listOf("名称", "容量"), listOf(
        listOf("甲", "100 MB"), listOf("乙", "2 GB"), listOf("甲乙", "—"), listOf("X", "1,200 MB")))

    @Test fun sortByValueWithoutMovingSourceOrLosingMissingValues() {
        assertTrue(data.numeric(1))
        assertFalse(data.numeric(0))
        assertEquals(listOf(0, 3, 1, 2), data.results("", -1, 1, false))
        assertEquals(listOf(1, 3, 0, 2), data.results("", -1, 1, true))
        assertEquals(listOf(0, 1, 2, 3), data.results("", -1, -1, false))
        assertEquals("名称\t容量\n乙\t2 GB\n甲\t100 MB", data.tsv(listOf(1, 0)))
    }
    @Test fun searchScopeAndDisplayLabels() {
        assertEquals(listOf(1, 2), data.results("乙", -1, -1, false))
        assertEquals(listOf(1), data.results("gb", 1, -1, false))
        assertTrue(data.results("乙", 1, -1, false).isEmpty())
        assertEquals("项目", cellText(" [项目](https://example.org) "))
        assertEquals("1.2%", cellText("**1.2%**"))
    }
    @Test fun sortNegativesAndRejectAmbiguousUnits() {
        val numbers = TableData(listOf("变化"), listOf(listOf("-10%"), listOf("−20%"), listOf("+2.5%")))
        assertEquals(listOf(1,0,2), numbers.results("", -1, 0, false))
        assertFalse(TableData(listOf("混合"), listOf(listOf("20元"), listOf("20秒"))).numeric(0))
    }
}
