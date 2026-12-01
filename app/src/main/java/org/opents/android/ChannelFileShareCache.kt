package org.opents.android

import androidx.core.content.FileProvider
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class ChannelFileShareProvider : FileProvider()

internal class ChannelFileShareCache(cacheDirectory: File) {
    private val root = cacheDirectory.resolve("channel-file-shares")

    fun stage(source: File, displayName: String): File {
        // The chooser and target may open the stream after the originating view closes.
        val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
        root.listFiles()?.forEach { folder ->
            if (folder.lastModified() < cutoff) folder.deleteRecursively()
        }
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
