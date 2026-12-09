package com.kitsunescan.lab

import com.kitsunescan.lab.tools.BenchmarkRound
import java.util.Locale

/** Summarizes only completed measurements; no estimated cold/warm runs. */
internal fun labBenchmarkSummary(rounds: List<BenchmarkRound>): List<String> {
    if (rounds.isEmpty()) return listOf("暂无已完成的测量轮次")
    val first = rounds.first()
    val warm = rounds.filter { it.sessionHit }.map { it.totalMs }.sorted()
    fun one(value: Double) = String.format(Locale.ROOT, "%.1f", value)
    return buildList {
        add("首轮（${if (first.sessionHit) "复用" else "冷启动"}）：${first.totalMs} ms")
        if (warm.isNotEmpty()) {
            val mid = warm.size / 2
            val median = if (warm.size % 2 == 1) warm[mid].toDouble()
                         else (warm[mid - 1].toDouble() + warm[mid]) / 2
            add("热启动均值：${one(warm.average())} ms")
            add("热启动中位 / 最大：${one(median)} / ${warm.last()} ms")
        } else add("暂无 Session 复用轮。")
        add("PSS 采样峰值：${rounds.maxOf { it.peakPssMiB }} MiB（非连续峰值）")
        add("Session 命中：${warm.size}/${rounds.size}（${one(warm.size * 100.0 / rounds.size)}%）")
    }
}
