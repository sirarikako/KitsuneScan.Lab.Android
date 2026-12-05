package com.kitsunescan.restoration

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import android.system.Os
import android.util.JsonReader
import java.io.File

enum class Backend(val label: String, val ep: String) {
    CPU("CPU FP32", "CPUExecutionProvider"),
    XNNPACK("XNNPACK + CPU", "XnnpackExecutionProvider"),
    GPU("QNN GPU（FP32模型）", "QNNExecutionProvider"),
    NPU("QNN HTP（FP16计算实验）", "QNNExecutionProvider");

    companion object {
        fun available(nativeLibraryDir: String): List<Backend> {
            val registered = OrtEnvironment.getAvailableProviders().map { it.name }
            return values().filter {
                when (it) {
                    CPU -> true
                    XNNPACK -> registered.any { name -> name.equals("XNNPACK", true) }
                    GPU, NPU -> registered.any { name -> name.equals("QNN", true) } &&
                        File(nativeLibraryDir, if (it == GPU) "libQnnGpu.so" else "libQnnHtp.so").isFile
                }
            }
        }

        fun configureDspPath(nativeLibraryDir: String) {
            if (!File(nativeLibraryDir, "libQnnHtp.so").isFile) return
            val old = Os.getenv("ADSP_LIBRARY_PATH").orEmpty()
            val dirs = (
                listOf(nativeLibraryDir) + old.split(';') + listOf(
                    "/odm/lib/rfsa/adsp",
                    "/vendor/lib/rfsa/adsp",
                    "/system/lib/rfsa/adsp",
                    "/system/vendor/lib/rfsa/adsp",
                    "/dsp"
                )
            ).filter { it.isNotBlank() }.distinct()
            Os.setenv("ADSP_LIBRARY_PATH", dirs.joinToString(";"), true)
        }
    }

    @ExperimentalRestorationApi
    fun configure(opt: OrtSession.SessionOptions, threads: Int, nativeLibraryDir: String, strict: Boolean) {
        opt.setInterOpNumThreads(1)
        opt.setIntraOpNumThreads(if (this == XNNPACK) 1 else threads)
        when (this) {
            CPU -> Unit
            XNNPACK -> {
                opt.addConfigEntry("session.intra_op.allow_spinning", "0")
                opt.addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
            }
            GPU, NPU -> {
                if (this == NPU) configureDspPath(nativeLibraryDir)
                opt.setSessionLogLevel(OrtLoggingLevel.ORT_LOGGING_LEVEL_VERBOSE)
                opt.setSessionLogVerbosityLevel(1)
                val lib = File(nativeLibraryDir, if (this == GPU) "libQnnGpu.so" else "libQnnHtp.so")
                require(lib.isFile) { "${lib.name} 不存在；请使用包含此后端的 QNN APK" }
                val config = mutableMapOf("backend_path" to lib.absolutePath)
                if (this == NPU) config["enable_htp_fp16_precision"] = "1"
                opt.addQnn(config)
            }
        }
        if (strict && this != CPU) opt.addConfigEntry("session.disable_cpu_ep_fallback", "1")
    }
}

class BackendVerificationException(message: String) : IllegalArgumentException(message)

data class ProviderStats(val calls: Int, val micros: Long)

@ExperimentalRestorationApi
data class ProviderTrace(val providers: Map<String, ProviderStats>) {
    fun describe(): String = if (providers.isEmpty()) {
        "无可用算子记录"
    } else {
        providers.entries.sortedByDescending { it.value.micros }.joinToString(" / ") {
            "${it.key}: ${it.value.calls}次, ${it.value.micros / 1000}ms"
        }
    }

    fun requireBackend(backend: Backend, strict: Boolean) {
        if (providers.keys.none { it.equals(backend.ep, ignoreCase = true) }) {
            throw BackendVerificationException("所选后端未执行任何已记录算子：${backend.label}；实际 ${describe()}")
        }
        if (strict && backend != Backend.CPU && providers.keys.any { it.equals("CPUExecutionProvider", true) }) {
            throw BackendVerificationException("严格模式禁止 CPU 回退：${describe()}")
        }
    }

    companion object {
        // ORT trace contains Node kernel_time events; count executed events, not graph operator coverage.
        fun read(file: File): ProviderTrace {
            val providers = linkedMapOf<String, ProviderStats>()
            JsonReader(file.reader()).use { reader ->
                reader.beginArray()
                while (reader.hasNext()) {
                    var category = ""
                    var name = ""
                    var duration = 0L
                    var provider = ""
                    reader.beginObject()
                    while (reader.hasNext()) {
                        when (reader.nextName()) {
                            "cat" -> category = reader.nextString()
                            "name" -> name = reader.nextString()
                            "dur" -> duration = reader.nextDouble().toLong()
                            "args" -> {
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    if (reader.nextName() == "provider") provider = reader.nextString()
                                    else reader.skipValue()
                                }
                                reader.endObject()
                            }
                            else -> reader.skipValue()
                        }
                    }
                    reader.endObject()
                    if (category == "Node" && name.endsWith("_kernel_time") && provider.isNotBlank()) {
                        val previous = providers[provider] ?: ProviderStats(0, 0)
                        providers[provider] = ProviderStats(previous.calls + 1, previous.micros + duration)
                    }
                }
                reader.endArray()
            }
            return ProviderTrace(providers)
        }
    }
}
