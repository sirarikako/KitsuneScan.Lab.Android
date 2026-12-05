package com.kitsunescan.restoration

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.File
import java.nio.file.Files

/** Single session owned by one serialized engine instance. Never close during an active run. */
@OptIn(ExperimentalRestorationApi::class)
internal class SessionCache : AutoCloseable {
    companion object {
        fun validateSessionContract(session: OrtSession, tile: Int) {
            require(session.inputNames == setOf("image") && session.outputNames == setOf("restored", "mask")) {
                "ONNX 输入/输出不符合 STRnet2 契约（期望输入 image，输出 restored/mask）"
            }
            val expectedShape = longArrayOf(1, 3, tile.toLong(), tile.toLong())
            val inputInfo = session.inputInfo["image"]?.info as? TensorInfo
            require(inputInfo != null && inputInfo.type == OnnxJavaType.FLOAT) {
                "ONNX 输入 image 类型必须为 FP32 Tensor"
            }
            require(inputInfo.shape.contentEquals(expectedShape)) {
                "模型尺寸与分块设置不匹配"
            }
            for (name in listOf("restored", "mask")) {
                val outputInfo = session.outputInfo[name]?.info as? TensorInfo
                require(outputInfo != null && outputInfo.type == OnnxJavaType.FLOAT) {
                    "ONNX 输出 $name 类型必须为 FP32 Tensor"
                }
                require(
                    outputInfo.shape.size == expectedShape.size &&
                        outputInfo.shape.indices.all {
                            outputInfo.shape[it] == expectedShape[it] || outputInfo.shape[it] < 0
                        }
                ) {
                    "ONNX 输出 $name 尺寸与分块设置不匹配"
                }
            }
        }

        /** Validates ONNX model loadability and STRnet2 tensor contract via a temporary CPU session. */
        fun validateModelFile(model: File, tile: Int) {
            require(model.isFile) { "Model file does not exist: ${model.path}" }
            var options: OrtSession.SessionOptions? = null
            var session: OrtSession? = null
            try {
                val opt = OrtSession.SessionOptions()
                options = opt
                opt.setInterOpNumThreads(1)
                opt.setIntraOpNumThreads(1)
                val created = OrtEnvironment.getEnvironment().createSession(model.absolutePath, opt)
                session = created
                validateSessionContract(created, tile)
            } finally {
                try {
                    session?.close()
                } finally {
                    options?.close()
                }
            }
        }

        private fun createProfileDir(cacheDir: File?): File {
            if (cacheDir != null) {
                if (!cacheDir.exists()) {
                    check(cacheDir.mkdirs() || cacheDir.isDirectory) {
                        "Failed to create profile cache directory: ${cacheDir.path}"
                    }
                }
                require(cacheDir.isDirectory) { "Profile cacheDir is not a directory: ${cacheDir.path}" }
                return Files.createTempDirectory(cacheDir.toPath(), "ort-profile-").toFile()
            }
            return Files.createTempDirectory("ort-profile-").toFile()
        }
    }

    data class Key(
        val path: String,
        val identity: String,
        val length: Long,
        val modified: Long,
        val tile: Int,
        val threads: Int,
        val backend: Backend,
        val libDir: String,
        val strict: Boolean
    )

    class Entry(
        val key: Key,
        val session: OrtSession,
        private val options: OrtSession.SessionOptions,
        private val profileDir: File
    ) : AutoCloseable {
        var verifiedTrace: ProviderTrace? = null
            private set

        fun verifyFirstRun(): ProviderTrace {
            verifiedTrace?.let { return it }
            val trace = ProviderTrace.read(File(session.endProfiling()))
            trace.requireBackend(key.backend, key.strict)
            verifiedTrace = trace
            return trace
        }

        override fun close() {
            try {
                session.close()
            } finally {
                try {
                    options.close()
                } finally {
                    profileDir.deleteRecursively()
                }
            }
        }
    }

    private var current: Entry? = null
    private var active = false
    val hasVerifiedSession: Boolean get() = current?.verifiedTrace != null

    /** Cache hits require an already verified session and compatible session-affecting options. */
    @Synchronized
    fun <T> useSession(
        model: File,
        identity: String,
        tile: Int,
        threads: Int,
        backend: Backend,
        libDir: String,
        strict: Boolean,
        profileCacheDir: File? = null,
        block: (Entry, Boolean) -> T
    ): T {
        check(!active) { "Session callback must not reenter" }
        require(model.isFile)
        val key = Key(model.canonicalPath, identity, model.length(), model.lastModified(), tile, threads, backend, libDir, strict)
        val previous = current
        val hit = previous != null && previous.key == key && previous.verifiedTrace != null
        if (!hit) {
            close()
            val dir = createProfileDir(profileCacheDir)
            var options: OrtSession.SessionOptions? = null
            var session: OrtSession? = null
            try {
                val opt = OrtSession.SessionOptions()
                options = opt
                backend.configure(opt, threads, libDir, strict)
                opt.enableProfiling(File(dir, "run").absolutePath)
                val created = OrtEnvironment.getEnvironment().createSession(model.absolutePath, opt)
                session = created
                validateSessionContract(created, tile)
                current = Entry(key, created, opt, dir)
            } catch (t: Throwable) {
                try {
                    session?.close()
                } finally {
                    try {
                        options?.close()
                    } finally {
                        dir.deleteRecursively()
                    }
                }
                throw t
            }
        }
        active = true
        try {
            val result = block(checkNotNull(current), hit)
            check(hasVerifiedSession) { "Session 未通过实际后端验证" }
            return result
        } catch (t: Throwable) {
            active = false
            close()
            throw t
        } finally {
            active = false
        }
    }

    @Synchronized
    override fun close() {
        check(!active) { "Cannot release active session" }
        val entry = current
        current = null
        entry?.close()
    }
}
