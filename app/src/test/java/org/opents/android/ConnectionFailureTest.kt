package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionFailureTest {
    @Test
    fun distinguishesLoginFailures() {
        val failures = mapOf(
            "Server refused connection: ServerInvalidPassword" to ConnectionFailure.SERVER_PASSWORD,
            "Server refused connection: ChannelInvalidPassword" to ConnectionFailure.CHANNEL_PASSWORD,
            "Server refused connection: ClientNicknameInUse" to ConnectionFailure.NICKNAME_IN_USE,
            "Server refused connection: ClientTooManyClonesConnected" to ConnectionFailure.IDENTITY_IN_USE,
            "The server needs an identity of level 10" to ConnectionFailure.IDENTITY_REJECTED,
            "Failed to resolve address: Failed to parse port: invalid digit" to ConnectionFailure.INVALID_ADDRESS,
            "Connect(TsProto(Timeout(\"Packet was not acked\")))" to ConnectionFailure.TIMEOUT,
            "Server connection timed out" to ConnectionFailure.TIMEOUT,
            "Failed to connect to server at \"rbq\": []" to ConnectionFailure.UNRESOLVED,
            "Server refused connection: Database" to ConnectionFailure.SERVER_REFUSED,
            "Unexpected error" to ConnectionFailure.OTHER,
        )
        for ((error, expected) in failures) {
            assertEquals(error, expected, ConnectionFailure.fromCore(error))
        }
    }

    @Test
    fun identifiesRejectedShortNicknamesWithoutMislabelingOtherParameters() {
        val rejected = "Server refused connection: ParameterInvalidSize"
        assertEquals(ConnectionFailure.NICKNAME_TOO_SHORT, ConnectionFailure.fromCore(rejected, " yj "))
        assertFalse(ConnectionFailure.NICKNAME_TOO_SHORT.canRetry)
        for (nickname in listOf("yj1", "中文", "")) {
            assertEquals(ConnectionFailure.SERVER_REFUSED, ConnectionFailure.fromCore(rejected, nickname))
        }
        assertEquals(ConnectionFailure.TIMEOUT, ConnectionFailure.fromCore("Server connection timed out", "yj"))
    }

    @Test
    fun invalidInvitesMustBeEditedBeforeRetrying() {
        assertFalse(ConnectionFailure.INVALID_INVITE.canRetry)
        assertTrue(ConnectionFailure.TIMEOUT.canRetry)
    }
}
