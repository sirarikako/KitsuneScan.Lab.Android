package com.kitsunescan.lab.tools

import android.graphics.Bitmap
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.channels.Channels

fun interface DiagnosticImage {
    fun writeTo(destination: OutputStream)
}

/** A private PNG whose backing file disappears when this handle closes, even on process exit. */
class DiagnosticPng private constructor(private val data: RandomAccessFile) : AutoCloseable, DiagnosticImage {
    @Synchronized
    override fun writeTo(destination: OutputStream) {
        data.seek(0)
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val size = data.read(buffer)
            if (size == -1) return
            destination.write(buffer, 0, size)
        }
    }

    override fun close() = data.close()

    companion object {
        fun capture(cacheDir: File, bitmap: Bitmap): DiagnosticPng {
            val temp = File.createTempFile("lab-stage-", ".png", cacheDir)
            try {
                val data = RandomAccessFile(temp, "rw")
                try {
                    // Unlink before encoding so a killed process cannot leave a scan in the cache.
                    check(temp.delete()) { "无法移除诊断临时文件" }
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, Channels.newOutputStream(data.channel))) {
                        "诊断 PNG 编码失败"
                    }
                    return DiagnosticPng(data)
                } catch (failure: Throwable) {
                    data.close()
                    throw failure
                }
            } finally {
                temp.delete()
            }
        }
    }
}
