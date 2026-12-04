package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Test

class TalkHistoryStorageTest {
    private fun entry(id: Int, bytes: Long, audio: Boolean = true) =
        TalkClip(id.toString(), id.toLong(), "Test", emptyList(), hasAudio = audio, storageBytes = bytes)

    @Test fun unlimitedAndDefaultRetainMoreThanOneHundredSmallMessages() {
        val history = (140 downTo 1).map { entry(it, 4_096) }
        assertEquals(history, history.withinStorageLimit(TalkGroupHistory.defaultLimit))
        assertEquals(history, history.withinStorageLimit(TalkGroupHistory.unlimited))
    }

    @Test fun exactLimitIncludesMetadataOnlyRecordsAndDropsOldestFirst() {
        val history = listOf(entry(3, 80), entry(2, 20, audio = false), entry(1, 40))
        assertEquals(history.take(2), history.withinStorageLimit(103))
        assertEquals(history.take(1), history.withinStorageLimit(102))
        assertEquals(emptyList<TalkClip>(), history.withinStorageLimit(81))
    }

    @Test fun fiveGigabyteLimitUsesLongArithmetic() {
        val history = (4 downTo 1).map { entry(it, 1_400_000_000L) }
        assertEquals(history.take(3), history.withinStorageLimit(5_000_000_000L))
        assertEquals(history, history.withinStorageLimit(TalkGroupHistory.unlimited))
    }
}
