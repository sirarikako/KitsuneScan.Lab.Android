package com.kitsunescan.lab

import com.kitsunescan.lab.tools.BenchmarkRound
import org.junit.Assert.*
import org.junit.Test

class LabBenchmarkSummaryTest {
    @Test
    fun measuredColdWarmAndHitRateAreNotInvented() {
        val rounds = listOf(
            BenchmarkRound(150L, 100L, 23L, false, ""),
            BenchmarkRound(80L, 50L, 30L, true, ""),
            BenchmarkRound(100L, 70L, 29L, true, "")
        )
        val stats = labBenchmarkSummary(rounds).joinToString("\n")
        assertTrue(stats.contains("冷启动）：150 ms"))
        assertTrue(stats.contains("均值：90.0 ms"))
        assertTrue(stats.contains("90.0 / 100 ms"))
        assertTrue(stats.contains("30 MiB"))
        assertTrue(stats.contains("2/3（66.7%）"))
        assertTrue(labBenchmarkSummary(emptyList()).single().contains("暂无"))
        assertTrue(labBenchmarkSummary(rounds.take(1)).joinToString().contains("暂无 Session 复用轮"))
    }
}
