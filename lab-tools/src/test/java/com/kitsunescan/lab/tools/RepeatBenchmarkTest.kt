package com.kitsunescan.lab.tools

import org.junit.Assert.*
import org.junit.Test

class RepeatBenchmarkTest {
    @Test fun warmMedianExcludesColdAndReportsPartialCompletion() {
        val rounds=listOf(
            BenchmarkRound(15938,7399,1005,false,"cold"),
            BenchmarkRound(9473,7300,1009,true,"warm"),
            BenchmarkRound(9527,7300,1008,true,"warm")
        )
        val summary=RepeatBenchmark.summary(rounds,10)
        assertTrue(summary.contains("完成 3/10"))
        assertTrue(summary.contains("中位数 9500ms"))
        assertTrue(summary.contains("最快 9473ms"))
        assertTrue(summary.contains("最慢 9527ms"))
        assertTrue(summary.contains("1005–1009MiB"))
    }
    @Test fun emptyAndColdOnly() {
        assertTrue(RepeatBenchmark.summary(emptyList(),10).contains("完成 0/10"))
        assertFalse(RepeatBenchmark.summary(listOf(BenchmarkRound(15000,7000,900,false,"")),10).contains("中位数"))
    }
}
