package com.kitsunescan.lab.tools

data class BenchmarkRound(val totalMs:Long,val runMs:Long,val peakPssMiB:Long,val sessionHit:Boolean,val log:String)

object RepeatBenchmark {
    fun summary(rounds:List<BenchmarkRound>,requested:Int):String {
        val lines=mutableListOf("连续稳定性测试：完成 ${rounds.size}/$requested 轮（同一图片）")
        if(rounds.isEmpty()) return lines.joinToString("\n")
        rounds.forEachIndexed { i,r ->
            lines.add("#${i+1} ${if(r.sessionHit) "复用" else "新建"} · 总计 ${r.totalMs}ms · ORT ${r.runMs}ms · PSS ${r.peakPssMiB}MiB")
        }
        val warm=rounds.filter{it.sessionHit}.map{it.totalMs}.sorted()
        if(warm.isNotEmpty()) {
            val median=if(warm.size%2==1)warm[warm.size/2] else (warm[warm.size/2-1]+warm[warm.size/2])/2
            lines.add("复用轮：中位数 ${median}ms · 最快 ${warm.first()}ms · 最慢 ${warm.last()}ms")
        }
        lines.add("PSS 采样峰值范围：${rounds.minOf{it.peakPssMiB}}–${rounds.maxOf{it.peakPssMiB}}MiB（非连续峰值）")
        return lines.joinToString("\n")
    }
}
