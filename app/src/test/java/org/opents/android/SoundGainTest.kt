package org.opents.android

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class SoundGainTest {
    private val tone = File("src/main/assets/soundpacks/minimal/intercom.receiveEnd.wav")
    private fun ByteArray.samples() = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()

    @Test fun persistedVolumeRetainsLegacyAndBoostedValues() {
        val saved = mutableMapOf<String, Float>()
        fun readBack() = SoundLevelPreference({ key, fallback -> saved[key] ?: fallback }, saved::set)
        assertEquals(1f, readBack().value, 0f)
        saved["volume"] = 0.8f
        assertEquals(0.8f, readBack().value, 0f)
        for (value in listOf(0f, 0.3f, 1f, 1.01f, 1.5f, 2f)) {
            readBack().set(value)
            assertEquals(value, readBack().value, 0f)
        }
        assertEquals(1f, soundVolume(Float.NaN), 0f)
        assertEquals(2f, soundVolume(3f), 0f)
        assertEquals(0f, soundVolume(-1f), 0f)
    }

    @Test fun allBuiltInSamplesHaveHeadroomForDoubleGain() {
        val files = listOf("assets/soundpacks", "res/raw").flatMap { directory ->
            File("src/main", directory).walkTopDown().filter { it.extension == "wav" }.toList()
        }
        assertEquals(96, files.size)
        files.forEach { file ->
            val wav = file.readBytes()
            val source = wav.copyOf()
            val gain = boostSound(wav)
            assertEquals(file.name, 2f, gain, 0f)
            assertArrayEquals(source.copyOf(44), wav.copyOf(44))
            val before = source.samples()
            val after = wav.samples()
            for (i in 22 until before.limit()) {
                if (before[i] * 2 != after[i].toInt()) fail("Wrong PCM gain for $file at $i")
            }
        }
    }

    @Test fun receiveTailAndSoundPoolUseTheSameEffectiveGain() {
        val wav = tone.readBytes()
        val before = readReceiveTone(wav).samples()
        val gain = boostSound(wav)
        val after = readReceiveTone(wav).samples()
        for (volume in listOf(1.01f, 1.5f, 2f)) {
            val level = playbackLevel(volume, gain)
            assertTrue(level in 0f..1f)
            for (i in 0 until before.limit()) {
                assertEquals(before[i] * volume, after[i] * level, 0.01f)
            }
        }
    }

    @Test fun loudImportedSamplesAreLimitedAsAWholeWithoutDistortionOrWrapping() {
        for (peak in listOf(-32768, 32767, 25000, -18000, 0)) {
            val wav = tone.readBytes()
            wav.fill(0, 44)
            val samples = wav.samples()
            samples.put(22, peak.toShort())
            samples.put(23, (-peak / 2).toShort())
            val gain = boostSound(wav)
            assertTrue(gain in 1f..2f)
            assertEquals(1f, playbackLevel(2f, gain), 0f)
            if (peak == 0 || abs(peak) >= 32767) assertEquals(1f, gain, 0f)
            assertEquals(peak * gain, samples[22].toFloat(), 0.51f)
            assertEquals((-peak / 2) * gain, samples[23].toFloat(), 0.51f)
            if (peak != 0) assertTrue(abs(samples[22].toInt()) >= 32767)
        }
    }
}
