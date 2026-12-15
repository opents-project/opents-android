package org.opents.android

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class SoundPacksTest {
    @Test fun builtInsContainMatchingEventsAndUsableReceiveTones() {
        assertEquals(22, soundEvents.size)
        assertEquals(soundSections.values.flatten().size, soundEvents.size)
        assertEquals(RoomCue.entries.toSet(), soundEvents.values.mapNotNull { it.room }.toSet())
        assertEquals(IntercomCue.entries.toSet(), soundEvents.values.mapNotNull { it.transmission }.toSet())
        SoundPack.builtIns.forEach { pack ->
            soundEvents.values.forEach { event ->
                when (val source = pack.source(event)) {
                    is SoundClip.Asset -> {
                        val file = File("src/main/assets", source.path)
                        assertTrue(source.path, file.isFile)
                        if (event.key == RECEIVE_END) {
                            assertTrue(readReceiveTone(file.readBytes()).isNotEmpty())
                        }
                    }
                    is SoundClip.Raw -> assertEquals("default", pack.id)
                    is SoundClip.Disk -> fail("No installed files for built-in packs")
                }
            }
        }
    }

    @Test fun startupRespectsExistingSwitchesWithoutEnablingNewMessageAlerts() {
        val legacy = mapOf("intercom" to false, "CHANNEL_CHANGED" to false, "DISCONNECTED" to false)
        fun isEnabled(key: String) = soundEvents.getValue(key).initialValue { k, fallback -> legacy[k] ?: fallback }
        assertFalse(isEnabled("room.changed"))
        assertFalse(isEnabled("self.moved"))
        assertFalse(isEnabled("self.kicked"))
        assertFalse(isEnabled("server.lost"))
        assertTrue(isEnabled("server.connected"))
        assertTrue(isEnabled("server.reconnected"))
        assertTrue(isEnabled("poke"))
        assertFalse(isEnabled("message.room"))
        assertFalse(isEnabled("intercom.start"))
        assertFalse(isEnabled("intercom.end"))
        assertFalse(isEnabled(RECEIVE_END))
        assertTrue(soundEvents.getValue("intercom.start").initialValue { k, _ -> k == "intercom.start" })
    }

    @Test fun partialPacksUseKnownFilenamesOnlyAndFallbackToDefault() {
        val root = Files.createTempDirectory("pack").toFile()
        try {
            File(root, "manifest.json").writeText(
                """{"formatVersion":1,"name":"Demo","sounds":{"poke":"poke.wav","server.connected":"../other.wav","mic.muted":"mic.muted.wav"}}""",
            )
            val poke = File(root, "poke.wav").apply { createNewFile() }
            val pack = readInstalledPack(root)
            assertEquals("Demo", pack.name)
            assertEquals(setOf("poke"), pack.keys)
            assertEquals(poke, (pack.source(soundEvents.getValue("poke")) as SoundClip.Disk).file)
            assertEquals(R.raw.cue_connected, (pack.source(soundEvents.getValue("server.connected")) as SoundClip.Raw).resource)
            assertEquals("soundpacks/minimal/mic.muted.wav", (pack.source(soundEvents.getValue("mic.muted")) as SoundClip.Asset).path)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun archiveLimitIsCheckedWhileReading() {
        val output = ByteArrayOutputStream()
        ByteArray(8).inputStream().copySoundArchive(output, limit = 8)
        assertEquals(8, output.size())
        assertThrows(IllegalArgumentException::class.java) {
            ByteArray(9).inputStream().copySoundArchive(output, limit = 8)
        }
        assertEquals(8, output.size())
    }

    @Test fun invalidReceiveToneDoesNotReachTheNativePlayer() {
        val wav = File("src/main/assets/soundpacks/minimal/intercom.receiveEnd.wav").readBytes()
        assertThrows(IllegalArgumentException::class.java) { readReceiveTone(wav.copyOf(wav.size - 2)) }
        wav[24] = 0
        assertThrows(IllegalArgumentException::class.java) { readReceiveTone(wav) }
    }
}
