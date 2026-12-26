package org.opents.android

import org.junit.Assert.*
import org.junit.Test
import uniffi.opents_core.ChatScope

class ClientNotificationsTest {
    @Test fun sleepModeOpensOnlyTheVoiceChannelWhenSupported() {
        val opened = mutableListOf<String?>()
        assertTrue(openVoiceNotificationSettings { opened += it; true })
        assertEquals(listOf("voice_session"), opened)
        assertTrue(NotificationKind.entries.none { it.channel == opened.single() })
    }

    @Test fun unsupportedChannelSettingsFallBackToAppNotifications() {
        val opened = mutableListOf<String?>()
        assertTrue(openVoiceNotificationSettings { opened += it; it == null })
        assertEquals(listOf("voice_session", null), opened)
        assertFalse(openVoiceNotificationSettings { false })
    }


    @Test fun splitChatPreferencesAndLegacyReceipts() {
        val scopes = listOf(ChatScope.Direct(1u, "uid"), ChatScope.Room(4uL), ChatScope.Server)
        assertEquals(3, scopes.map { it.notificationKind().channel }.distinct().size)
        scopes.forEach {
            val kind = it.notificationKind()
            assertTrue(kind.isChat)
            assertEquals(it is ChatScope.Direct, kind.defaultEnabled(null))
            assertFalse(kind.defaultEnabled(false))
            assertTrue(kind.defaultEnabled(true))
            assertEquals(kind, NotificationKind.fromReceipt("CHAT", it.draftKey()))
            assertEquals(kind, NotificationKind.fromReceipt(kind.name, it.draftKey()))
        }
        assertTrue(NotificationKind.DISCONNECT.defaultEnabled(false))
        assertEquals(NotificationKind.TALK_GROUP, NotificationKind.fromReceipt("WHISPER", null))
    }

    @Test fun onlyChatAndPokeUseSoundPacksInsteadOfChannelAlerts() {
        val kinds = mapOf(
            NotificationKind.DIRECT to "message.private",
            NotificationKind.ROOM to "message.room",
            NotificationKind.SERVER to "message.server",
            NotificationKind.POKE to "poke",
        )
        for (kind in NotificationKind.entries) {
            assertEquals(kinds[kind], kind.soundKey)
            kind.soundKey?.let { assertTrue(it in soundEvents) }
        }
    }

    @Test fun onlyEstablishedBackgroundLossOnceUntilRecovery() {
        val alert = DisconnectAlert()
        assertFalse(alert.observe(false, true, false))
        assertFalse(alert.observe(true, false, true))
        assertFalse(alert.observe(false, true, true))
        assertFalse(alert.observe(false, true, false))
        assertFalse(alert.observe(true, false, false))
        assertTrue(alert.observe(false, true, false))
        assertFalse(alert.observe(false, true, false))
        assertFalse(alert.observe(true, false, false))
        assertTrue(alert.observe(false, true, false))
    }
}
