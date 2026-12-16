package org.opents.android

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class UpdatesTest {
    @Test fun progressUsesKnownLengthOnlyAndNeverExceedsCompletion() {
        assertNull(updatePercent(1024, -1))
        assertNull(updatePercent(0, 0))
        assertEquals(50, updatePercent(128L shl 20, 256L shl 20))
        assertEquals(100, updatePercent(101, 100))
    }

    private val checksum = "BD".repeat(32)
    private fun entry(code: Number, url: String = "https://updates.example/opents.apk", sha: String = checksum) =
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

    @Test
    fun rejectsVersionCodesAndroidCannotInstall() {
        for (code in listOf<Number>(2_100_000_001L, 12.5, 0, -1)) {
            assertThrows(IllegalArgumentException::class.java) {
                selectUpdate("""{"stable":${entry(code)}}""", UpdateChannel.STABLE, 1)
            }
        }
    }

    @Test
    fun permitsHttpsReleaseAssetRedirectsAndRejectsUnsafeDestinations() {
        val origin = URI("https://github.com/opents-project/opents-android/releases/download/update-feed/updates.json")
        val download = URI("https://release-assets.githubusercontent.com/archive?signature=example%2F")
        assertEquals(download, requireUpdateHttps(origin.resolve(download)))
        assertEquals("https://github.com/assets/apk", requireUpdateHttps(origin.resolve("/assets/apk")).toString())
        for (destination in listOf("http://github.com/apk", "https://user@github.com/apk", "#fragment")) {
            assertThrows(IllegalArgumentException::class.java) { requireUpdateHttps(origin.resolve(destination)) }
        }
    }
}
