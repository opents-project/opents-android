package org.opents.android

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChannelDownloadStoreTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun store(server: String = "server", identity: String = "user", channel: ULong = 1uL) =
        ChannelDownloadStore(temporary.root, server, identity, channel)

    private val version = DownloadVersion(6uL, 123)
    private val path = "/directory/file"

    @Test fun reopensPartialAndCompleteDownloadsAndDiscardsAfterExport() {
        store().acquire(path).use {
            it.save(version, complete = false)
            it.file.writeText("abc")
        }
        assertEquals(DownloadState.PARTIAL, store().state(path, version))
        store().acquire(path).use {
            it.file.appendText("def")
            assertEquals(DownloadState.PARTIAL, it.state(version))
            it.save(version, complete = true)
        }
        assertEquals(DownloadState.COMPLETE, store().state(path, version))
        store().acquire(path).use {
            assertEquals("abcdef", it.file.readText())
            it.discard()
        }
        assertEquals(DownloadState.NONE, store().state(path, version))
    }

    @Test fun isolatesVersionsAndStorageScopes() {
        store().acquire(path).use {
            it.save(version, complete = false)
            it.file.writeText("abc")
        }
        assertEquals(DownloadState.CHANGED, store().state(path, version.copy(modifiedAt = 124)))
        assertEquals(DownloadState.CHANGED, store().state(path, version.copy(size = 2uL)))
        assertEquals(DownloadState.NONE, store(server = "another").state(path, version))
        assertEquals(DownloadState.NONE, store(identity = "another").state(path, version))
        assertEquals(DownloadState.NONE, store(channel = 2uL).state(path, version))
        assertEquals(DownloadState.NONE, store().state("/other/file", version))
        store().acquire(path).use { it.invalidate() }
        assertEquals(DownloadState.CHANGED, store().state(path, version))
    }

    @Test fun excludesConcurrentWritersAndRejectsInvalidPaths() {
        store().acquire(path).use {
            assertThrows(IOException::class.java) { store().acquire(path) }
            store(identity = "another").acquire(path).close()
        }
        store().acquire(path).close()
        assertThrows(IllegalArgumentException::class.java) { store().acquire("/../file") }
    }
}
