package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdatesTest {
    private val checksum = "BD".repeat(32)
    private fun entry(code: Int, url: String = "https://updates.example/opents.apk", sha: String = checksum) =
        """{"versionCode":$code,"versionName":"build-$code","apk":"$url","sha256":"$sha"}"""

    @Test
    fun selectsOnlyTheChosenChannel() {
        val feed = """{"stable":${entry(12)},"prerelease":${entry(14)},"snapshot":${entry(18)}}"""
        assertEquals(12L, selectUpdate(feed, UpdateChannel.STABLE, 1)?.code)
        assertEquals(14L, selectUpdate(feed, UpdateChannel.PRERELEASE, 1)?.code)
        assertEquals(18L, selectUpdate(feed, UpdateChannel.SNAPSHOT, 1)?.code)
        assertEquals(checksum.lowercase(), selectUpdate(feed, UpdateChannel.STABLE, 1)?.sha256)
        assertNull(selectUpdate(feed, UpdateChannel.STABLE, 12))
        assertNull(selectUpdate(feed, UpdateChannel.PRERELEASE, 18))
        assertNull(selectUpdate("""{"stable":${entry(12)}}""", UpdateChannel.SNAPSHOT, 1))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsCleartextDownload() {
        selectUpdate("""{"stable":${entry(12, "http://updates.example/file.apk")}}""", UpdateChannel.STABLE, 1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidSha256() {
        selectUpdate("""{"stable":${entry(12, sha = "abcd")}}""", UpdateChannel.STABLE, 1)
    }
}
