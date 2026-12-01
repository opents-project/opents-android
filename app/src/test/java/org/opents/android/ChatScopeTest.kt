package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import uniffi.opents_core.ChatScope

class ChatScopeTest {
    @Test
    fun directDraftFollowsTheIdentityAcrossReconnect() {
        assertEquals(ChatScope.Direct(4u, "same uid").draftKey(), ChatScope.Direct(9u, "same uid").draftKey())
        assertNotEquals(ChatScope.Direct(4u, "first uid").draftKey(), ChatScope.Direct(4u, "second uid").draftKey())
    }

    @Test
    fun channelDraftsAreIndependent() {
        assertNotEquals(ChatScope.Channel(1uL).draftKey(), ChatScope.Channel(2uL).draftKey())
        assertNotEquals(ChatScope.Channel(1uL).draftKey(), ChatScope.Server.draftKey())
    }
}
