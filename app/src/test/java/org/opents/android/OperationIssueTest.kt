package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.opents_core.JoinFailure
import uniffi.opents_core.SubscriptionFailure
import uniffi.opents_core.TalkPowerFailure

class OperationIssueTest {
    @Test
    fun joinWrongPasswordAndFullChannelKeepServerCodes() {
        assertEquals(
            OperationIssue(R.string.connection_channel_password, serverCode = 0x030du),
            OperationIssue.fromJoin(JoinFailure.ServerRejected(0x030du, "ChannelInvalidPassword")),
        )
        assertEquals(
            OperationIssue(R.string.operation_channel_full, serverCode = 0x0309u),
            OperationIssue.fromJoin(JoinFailure.ServerRejected(0x0309u, "ChannelMaxclientsReached")),
        )
    }

    @Test
    fun structuredPermissionFailuresKeepThePermissionNumber() {
        val expected = OperationIssue(R.string.operation_permission_denied, permission = 129u)
        assertEquals(expected, OperationIssue.fromJoin(JoinFailure.PermissionDenied(129u)))
        assertEquals(expected, OperationIssue.fromSubscription(SubscriptionFailure.PermissionDenied(129u)))
        assertEquals(expected, OperationIssue.fromTalkPower(TalkPowerFailure.PermissionDenied(129u)))
    }

    @Test
    fun recordingStatusFailuresIdentifyTheActionAndKeepServerCodes() {
        assertEquals(
            OperationIssue(R.string.recording_permission_denied, permission = 129u),
            OperationIssue.fromRecordingStatus(TalkPowerFailure.PermissionDenied(129u)),
        )
        assertEquals(
            OperationIssue(R.string.recording_permission_denied),
            OperationIssue.fromRecordingStatus(TalkPowerFailure.PermissionDenied(null)),
        )
        assertEquals(
            OperationIssue(R.string.recording_status_rejected, serverCode = 0xffffu),
            OperationIssue.fromRecordingStatus(TalkPowerFailure.ServerRejected(0xffffu, "Unknown")),
        )
        assertEquals(
            OperationIssue(R.string.recording_status_unconfirmed),
            OperationIssue.fromRecordingStatus(TalkPowerFailure.NotConfirmed),
        )
        assertEquals(
            OperationIssue(R.string.recording_status_busy),
            OperationIssue.fromRecordingStatus(TalkPowerFailure.Busy),
        )
    }

    @Test
    fun mapsLegacyChannelErrorsWithoutChangingTheCoreContract() {
        val fallback = R.string.operation_channel_change_failed
        assertEquals(
            OperationIssue(R.string.operation_permission_denied, permission = 150u),
            OperationIssue.fromCore("PermissionsClientInsufficient (permission 150)", fallback),
        )
        assertEquals(
            OperationIssue(R.string.operation_channel_name_in_use, serverCode = 0x0303u),
            OperationIssue.fromCore("ChannelNameInuse", fallback),
        )
        assertEquals(
            OperationIssue(R.string.operation_channel_not_confirmed),
            OperationIssue.fromCore("No confirmation. Check the channel list before retrying.", fallback),
        )
        assertEquals(
            OperationIssue(R.string.operation_invalid_topic),
            OperationIssue.fromCore("Enter a single-line topic of up to 255 UTF-8 bytes.", fallback),
        )
    }

    @Test
    fun knownMemberAndConnectionFailuresHaveDistinctMessages() {
        assertEquals(
            OperationIssue(R.string.member_unavailable),
            OperationIssue.fromTalkPower(TalkPowerFailure.MemberUnavailable),
        )
        assertEquals(
            OperationIssue(R.string.operation_channel_unavailable),
            OperationIssue.fromSubscription(SubscriptionFailure.Unavailable),
        )
        assertEquals(
            OperationIssue(R.string.operation_interrupted),
            OperationIssue.fromJoin(JoinFailure.Other("Connection interrupted")),
        )
    }

    @Test
    fun unknownCodesAndCoreDetailsRemainUsableForTroubleshooting() {
        assertEquals(
            OperationIssue(R.string.operation_server_rejected, serverCode = 0xffffu),
            OperationIssue.fromJoin(JoinFailure.ServerRejected(0xffffu, "Unexpected code")),
        )
        assertEquals(
            OperationIssue(R.string.operation_channel_change_failed, details = "Unknown core rejection"),
            OperationIssue.fromCore("Unknown core rejection", R.string.operation_channel_change_failed),
        )
    }
}
