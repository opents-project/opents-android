package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerInviteTest {
    @Test
    fun loadsOptionsWithTeamSpeakPrecedence() {
        val invite = parseServerInvite("ts3server://[::1]:9987/fallback?port=9991&channel=ignored&cid=7&nickname=Android%20QA&token=a+b")!!
        assertEquals("[::1]:9991", invite.login.address)
        assertEquals("/7", invite.login.channel)
        assertEquals("Android QA", invite.login.nickname)
        assertEquals("a+b", invite.privilegeKey)
    }

    @Test
    fun validatesFieldsAndProducesAnInviteWithoutSecrets() {
        assertNull(parseServerInvite("ts3server://server.example?port=65536"))
        assertNull(parseServerInvite("ts3server://server.example?cid=1&cid=2"))
        assertNull(parseServerInvite("ts3server://alice:secret@server.example"))
        assertNull(serverInviteUrl("server.example?password=secret"))
        assertEquals("ts3server://server.example:9987?cid=8", serverInviteUrl("server.example:9987", 8uL))
    }
}
