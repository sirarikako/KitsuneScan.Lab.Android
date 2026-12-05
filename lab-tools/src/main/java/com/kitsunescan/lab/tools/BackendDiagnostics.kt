package com.kitsunescan.lab.tools

import com.kitsunescan.restoration.*

import ai.onnxruntime.*
import android.os.SystemClock
import java.io.File
import java.nio.FloatBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

@OptIn(ExperimentalRestorationApi::class)
object BackendDiagnostics {
    fun timestamp()=SimpleDateFormat("MM-dd HH:mm:ss.SSS",Locale.US).format(Date())
    // Small fixed Conv + Relu model with identity 1x1 convolution. No third-party weights.
    fun probe(model:ByteArray, cache:File, libDir:String, backend:Backend, threads:Int):String {
        val dir=java.nio.file.Files.createTempDirectory(cache.toPath(),"backend-probe-").toFile()
        try {
            val env=OrtEnvironment.getEnvironment()
            val input=FloatArray(3*16*16){ ((it%17)-8)/8f }
            val expected=FloatArray(input.size){ input[it].coerceAtLeast(0f) }
            val started=SystemClock.elapsedRealtime()
            OrtSession.SessionOptions().use { opt ->
                backend.configure(opt,threads,libDir,backend!=Backend.CPU)
                opt.enableProfiling(File(dir,"probe").absolutePath)
                env.createSession(model,opt).use { session ->
                    val loaded=SystemClock.elapsedRealtime()
                    var maxError=0f
                    OnnxTensor.createTensor(env,FloatBuffer.wrap(input),longArrayOf(1,3,16,16)).use { tensor ->
                        session.run(mapOf("image" to tensor)).use { result ->
                            val out=result.get("output").orElseThrow() as OnnxTensor
                            require(out.info.shape.contentEquals(longArrayOf(1,3,16,16)))
                            val values=out.floatBuffer
                            for(i in expected.indices) {
                                val v=values.get(i)
                                require(v.isFinite()) { "探针输出非有限数" }
                                maxError=maxOf(maxError,abs(v-expected[i]))
                            }
                        }
                    }
                    val elapsed=SystemClock.elapsedRealtime()-loaded
                    val trace=ProviderTrace.read(File(session.endProfiling()))
                    trace.requireBackend(backend,backend!=Backend.CPU)
                    require(maxError<=.01f) { "探针数值误差超限：$maxError" }
                    return "硬件探针通过：${backend.label}\n实际 EP: ${trace.describe()}\n加载 ${loaded-started}ms · 执行 ${elapsed}ms · 最大误差 $maxError\n仅证明小型 Conv/Relu 可执行，不代表 STRnet2 已兼容。"
                }
            }
        } finally { dir.deleteRecursively() }
    }

    // Best effort, own-process logs only. Never upload automatically.
    fun nativeLogs(since:String):String {
        val result=java.util.concurrent.atomic.AtomicReference("")
        var process:Process?=null
        return try {
            val p=ProcessBuilder("logcat","-d","--pid=${android.os.Process.myPid()}","-T",since,"-v","brief")
                .redirectErrorStream(true).start()
            process=p
            val reader=Thread {
                try {
                    val recent=ArrayDeque<String>()
                    p.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            if(Regex("qnn|htp|opencl|cdsprpc|fastrpc|onnxruntime|fallback|dlopen|VerifyEachNode",RegexOption.IGNORE_CASE).containsMatchIn(line)) {
                                if(recent.size>=35) recent.removeFirst()
                                recent.addLast(line.take(500))
                            }
                        }
                    }
                    result.set(recent.joinToString("\n"))
                } catch(_:Exception) {}
            }.apply { isDaemon=true; start() }
            if(!p.waitFor(3,TimeUnit.SECONDS)) p.destroyForcibly()
            reader.join(500)
            val logs=result.get()
            if(logs.isBlank()) "未读取到本进程原生诊断日志（系统可能限制 logcat）。" else "原生诊断（本进程）：\n$logs"
        } catch(_:Exception) { "无法读取本进程原生诊断日志。" }
        finally { process?.destroyForcibly() }
    }
}
