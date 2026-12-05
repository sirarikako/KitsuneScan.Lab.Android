package com.kitsunescan.restoration

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.File

/** Single session owned by one serialized engine instance. Never close during an active run. */
@OptIn(ExperimentalRestorationApi::class)
internal class SessionCache : AutoCloseable {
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
        block: (Entry, Boolean) -> T
    ): T {
        check(!active) { "Session callback must not reenter" }
        require(model.isFile)
        val key = Key(model.canonicalPath, identity, model.length(), model.lastModified(), tile, threads, backend, libDir, strict)
        val previous = current
        val hit = previous != null && previous.key == key && previous.verifiedTrace != null
        if (!hit) {
            close()
            val dir = java.nio.file.Files.createTempDirectory(requireNotNull(model.parentFile).toPath(), "ort-profile-").toFile()
            var options: OrtSession.SessionOptions? = null
            var session: OrtSession? = null
            try {
                val opt = OrtSession.SessionOptions()
                options = opt
                backend.configure(opt, threads, libDir, strict)
                opt.enableProfiling(File(dir, "run").absolutePath)
                val created = OrtEnvironment.getEnvironment().createSession(model.absolutePath, opt)
                session = created
                require(created.inputNames == setOf("image") && created.outputNames == setOf("restored", "mask")) {
                    "ONNX 输入/输出不符合实验契约"
                }
                val shape = longArrayOf(1, 3, tile.toLong(), tile.toLong())
                require((created.inputInfo["image"]!!.info as TensorInfo).shape.contentEquals(shape)) {
                    "模型尺寸与分块设置不匹配"
                }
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
