package org.opents.android

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import org.json.JSONObject

internal data class DownloadVersion(val size: ULong, val modifiedAt: Long)

internal enum class DownloadState { NONE, PARTIAL, COMPLETE, CHANGED }

internal class ChannelDownloadStore(
    private val root: File,
    private val server: String,
    private val identity: String,
    private val channel: ULong,
) {
    fun state(path: String, version: DownloadVersion): DownloadState =
        stateIn(folder(path), version)

    fun acquire(path: String): Lease {
        val folder = folder(path)
        if (!folder.mkdirs() && !folder.isDirectory) throw IOException("Cannot open download storage.")
        val handle = RandomAccessFile(File(folder, "lock"), "rw")
        try {
            val lock = try {
                handle.channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            } ?: throw IOException("Another transfer is using this download.")
            return Lease(folder, handle, lock)
        } catch (failure: Exception) {
            handle.close()
            throw failure
        }
    }

    private fun folder(path: String): File {
        require(path.startsWith('/') && path.drop(1).split('/').all {
            it.isNotEmpty() && it != "." && it != ".." && '\\' !in it && it.none(Char::isISOControl)
        }) { "Invalid download path." }
        val key = listOf(server, identity, channel.toString(), path).joinToString("") {
            "${it.encodeToByteArray().size}.$it"
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(key.encodeToByteArray())
        return root.resolve(digest.joinToString("") { "%02x".format(it) })
    }

    class Lease internal constructor(
        private val folder: File,
        private val handle: RandomAccessFile,
        private val lock: FileLock,
    ) : Closeable {
        val file = File(folder, "content")
        private val receipt = File(folder, "receipt.json")

        fun state(version: DownloadVersion) = stateIn(folder, version)

        fun save(version: DownloadVersion, complete: Boolean) {
            val temporary = File.createTempFile("receipt-", ".tmp", folder)
            try {
                val payload = JSONObject().put("size", version.size.toString())
                    .put("modifiedAt", version.modifiedAt).put("complete", complete)
                temporary.outputStream().use {
                    it.write(payload.toString().encodeToByteArray())
                    it.fd.sync()
                }
                Files.move(temporary.toPath(), receipt.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } finally {
                temporary.delete()
            }
        }

        fun invalidate() {
            Files.deleteIfExists(receipt.toPath())
        }

        fun discard() {
            Files.deleteIfExists(file.toPath())
            invalidate()
        }

        override fun close() {
            try {
                lock.release()
            } finally {
                handle.close()
            }
        }
    }
}

private fun stateIn(folder: File, version: DownloadVersion): DownloadState {
    val file = File(folder, "content")
    if (!file.exists()) return DownloadState.NONE
    if (!file.isFile || file.length().toULong() > version.size) return DownloadState.CHANGED

    val receipt = runCatching { JSONObject(File(folder, "receipt.json").readText()) }.getOrNull()
    if (receipt?.optString("size") != version.size.toString() ||
        receipt.optLong("modifiedAt", Long.MIN_VALUE) != version.modifiedAt) return DownloadState.CHANGED
    return when {
        receipt.optBoolean("complete") && file.length().toULong() == version.size -> DownloadState.COMPLETE
        file.length() > 0 -> DownloadState.PARTIAL
        else -> DownloadState.NONE
    }
}
