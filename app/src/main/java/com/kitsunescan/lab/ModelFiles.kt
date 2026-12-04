package com.kitsunescan.lab

import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.enums.EncryptionMethod
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

object ModelFiles {
    private const val LIMIT = 200_000_000L
    private fun copy(source: InputStream, target: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        target.outputStream().use { dest ->
            val buffer = ByteArray(65536)
            var count = 0L
            while (true) {
                val n = source.read(buffer)
                if (n < 0) break
                count += n
                require(count <= LIMIT) { "模型文件过大" }
                digest.update(buffer, 0, n)
                dest.write(buffer, 0, n)
            }
            require(count > 0) { "空文件" }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    // Never extract arbitrary entry paths. The previous valid file survives all failures.
    fun importModel(source: InputStream, target: File, tile: Int, password: CharArray? = null): String {
        val parent = requireNotNull(target.parentFile)
        val pending = File.createTempFile("model-", ".pending", parent)
        var archive: File? = null
        try {
            val hash = if (password == null) {
                copy(source, pending)
            } else {
                require(tile == 256 || tile == 512)
                val zipPath = File.createTempFile("encrypted-", ".zip", parent)
                archive = zipPath
                copy(source, zipPath)
                val zip = ZipFile(zipPath, password)
                val name = "strnet2-$tile.onnx"
                val headers = zip.fileHeaders
                require(headers.size == 1 && headers[0].fileName == name) { "请选择与分块对应的加密模型 ZIP（先解开 Actions 外层 ZIP）" }
                val header = headers[0]
                require(!header.isDirectory && header.isEncrypted && header.encryptionMethod == EncryptionMethod.AES) { "模型包不是 AES 加密文件" }
                require(header.uncompressedSize in 1..LIMIT)
                zip.getInputStream(header).use { copy(it, pending) }
            }
            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            return hash
        } finally {
            password?.fill('\u0000')
            pending.delete()
            archive?.delete()
        }
    }
}
