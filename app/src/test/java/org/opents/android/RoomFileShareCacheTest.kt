package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoomFileShareCacheTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun shareCopiesAreIndependentOfExportSourceAndEachOther() {
        val source = files.newFile()
        val cache = RoomFileShareCache(files.root)
        source.writeText("one")
        val first = cache.stage(source, "report.csv")
        source.writeText("two")
        val second = cache.stage(source, "report.csv")
        source.delete()

        assertNotEquals(first, second)
        assertEquals("one", first.readText())
        assertEquals("two", second.readText())
        assertEquals("csv", first.extension)
        cache.discard(first)
        assertFalse(first.exists())
        assertTrue(second.exists())
    }

    @Test fun oldShareCopiesExpireAndNamesCannotCreateRelativePaths() {
        val source = files.newFile()
        val cache = RoomFileShareCache(files.root)
        val old = cache.stage(source, "file.csv")
        assertTrue(old.parentFile!!.setLastModified(1L))
        val current = cache.stage(source, "name.with/child")
        assertFalse(old.exists())
        assertEquals("content", current.name)
        assertEquals("channel-file-shares", current.parentFile!!.parentFile!!.name)
    }

    @Test fun startupExpiresOnlyOldTemporaryTransfersWithoutANewShare() {
        val cache = RoomFileShareCache(files.root)
        val source = files.newFile("report.csv")
        val old = cache.stage(source, source.name)
        val fresh = cache.stage(source, source.name)
        val upload = files.newFile("upload-123.part")
        val avatar = files.newFile("avatar-456.png")
        val art = files.newFolder("art-789")
        art.resolve("image").writeText("cached")
        val other = files.newFile("upload-report.part")
        val active = files.newFile("upload-789.part")
        listOf(source, old.parentFile!!, upload, avatar, art, other).forEach { assertTrue(it.setLastModified(1L)) }

        cache.cleanExpiredTransfers()

        listOf(source, fresh, other, active).forEach { assertTrue(it.exists()) }
        listOf(old, upload, avatar, art).forEach { assertFalse(it.exists()) }
    }

    @Test fun recognizesOnlyTheTwoUploadQuotaErrors() {
        assertEquals(R.string.room_file_server_upload_quota, uploadQuotaMessage("FileTransferServerQuotaExceeded"))
        assertEquals(R.string.room_file_client_upload_quota, uploadQuotaMessage("FileTransferClientQuotaExceeded"))
        assertNull(uploadQuotaMessage("FileTransferLimitReached"))
        assertNull(uploadQuotaMessage(null))
    }
}
