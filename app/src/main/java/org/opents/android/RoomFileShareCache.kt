package org.opents.android

import androidx.core.content.FileProvider
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class RoomFileShareProvider : FileProvider()

internal class RoomFileShareCache(private val cacheDirectory: File) {
    private val root = cacheDirectory.resolve("channel-file-shares")

    // Only run at startup. An interrupted upload or avatar import can leave its
    // temporary copy behind if the process was killed before the finally block.
    fun cleanExpiredTransfers() {
        val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
        expireShares(cutoff)
        val copy = Regex("""(?:upload--?[0-9]+[.]part|avatar--?[0-9]+[.]png)""")
        val artwork = Regex("""art--?[0-9]+""")
        cacheDirectory.listFiles()?.forEach { item ->
            if (item.lastModified() !in 1L until cutoff || Files.isSymbolicLink(item.toPath())) return@forEach
            when {
                copy.matches(item.name) && item.isFile -> item.delete()
                artwork.matches(item.name) && item.isDirectory -> {
                    item.resolve("image").delete()
                    item.delete()
                }
            }
        }
    }

    private fun expireShares(cutoff: Long) {
        if (Files.isSymbolicLink(root.toPath())) return
        val share = Regex("""share--?[0-9]+""")
        root.listFiles()?.forEach { folder ->
            if (!share.matches(folder.name) || !folder.isDirectory || folder.lastModified() !in 1L until cutoff ||
                Files.isSymbolicLink(folder.toPath())) return@forEach
            folder.listFiles()?.forEach { file ->
                if (file.nameWithoutExtension == "content" && file.isFile) file.delete()
            }
            folder.delete()
        }
    }

    fun stage(source: File, displayName: String): File {
        // The chooser and target may open the stream after the originating view closes.
        expireShares(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1))
        check(root.mkdirs() || root.isDirectory)
        val folder = Files.createTempDirectory(root.toPath(), "share-").toFile()
        val extension = displayName.substringAfterLast('.', "").takeIf {
            it.isNotEmpty() && it.length <= 24 && it.all { char -> char.isLetterOrDigit() && char.code < 128 }
        }
        val filename = if (extension == null) "content" else "content.$extension"
        try {
            return source.copyTo(folder.resolve(filename)).also {
                folder.setLastModified(System.currentTimeMillis())
            }
        } catch (failure: Exception) {
            folder.deleteRecursively()
            throw failure
        }
    }

    fun discard(staged: File) {
        staged.parentFile?.deleteRecursively()
    }
}
