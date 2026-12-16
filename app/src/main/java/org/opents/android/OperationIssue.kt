package org.opents.android

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import uniffi.opents_core.JoinFailure
import uniffi.opents_core.SubscriptionFailure
import uniffi.opents_core.TalkPowerFailure

internal data class OperationIssue(
    val label: Int,
    val permission: UInt? = null,
    val serverCode: UInt? = null,
    val details: String? = null,
) {
    @Composable
    fun message(): String = format { id, arguments -> stringResource(id, *arguments) }

    fun message(context: Context): String = format { id, arguments -> context.getString(id, *arguments) }

    private inline fun format(text: (Int, Array<Any>) -> String): String {
        val message = text(label, emptyArray())
        return when {
            permission != null -> text(R.string.operation_permission_reference, arrayOf(message, permission.toString()))
            serverCode != null -> text(R.string.operation_server_reference, arrayOf(message, serverCode.toString()))
            !details.isNullOrBlank() -> text(R.string.operation_detail_reference, arrayOf(message, details))
            else -> message
        }
    }

    companion object {
        private val permissionResult = Regex("""PermissionsClientInsufficient(?: \(permission (\d+)\))?""")

        private val moderationPermissionResult = Regex("""Server denied permission \(#(\d+)\)""")

        fun fromJoin(failure: JoinFailure): OperationIssue = when (failure) {
            is JoinFailure.PermissionDenied -> denied(failure.permission)
            is JoinFailure.ServerRejected -> rejected(failure.code)
            is JoinFailure.Other -> fromCore(failure.message, R.string.room_join_failed)
        }

        fun fromTalkPower(failure: TalkPowerFailure): OperationIssue = when (failure) {
            is TalkPowerFailure.PermissionDenied -> denied(failure.permission)
            is TalkPowerFailure.ServerRejected -> rejected(failure.code)
            TalkPowerFailure.NotConfirmed -> OperationIssue(R.string.operation_not_confirmed)
            TalkPowerFailure.Interrupted -> OperationIssue(R.string.operation_interrupted)
            TalkPowerFailure.Busy -> OperationIssue(R.string.operation_busy)
            TalkPowerFailure.RoomChanged -> OperationIssue(R.string.operation_room_changed)
            TalkPowerFailure.MemberUnavailable -> OperationIssue(R.string.member_unavailable)
            is TalkPowerFailure.Other -> fromCore(failure.message, R.string.operation_failed)
        }

        fun fromRecordingStatus(failure: TalkPowerFailure): OperationIssue = when (failure) {
            is TalkPowerFailure.PermissionDenied ->
                OperationIssue(R.string.recording_permission_denied, permission = failure.permission)
            is TalkPowerFailure.ServerRejected ->
                OperationIssue(R.string.recording_status_rejected, serverCode = failure.code)
            TalkPowerFailure.NotConfirmed -> OperationIssue(R.string.recording_status_unconfirmed)
            TalkPowerFailure.Busy -> OperationIssue(R.string.recording_status_busy)
            else -> fromTalkPower(failure)
        }

        fun fromSubscription(failure: SubscriptionFailure): OperationIssue = when (failure) {
            is SubscriptionFailure.PermissionDenied -> denied(failure.permission)
            is SubscriptionFailure.ServerRejected -> rejected(failure.code)
            SubscriptionFailure.NotConfirmed -> OperationIssue(R.string.operation_not_confirmed)
            SubscriptionFailure.Interrupted -> OperationIssue(R.string.operation_interrupted)
            SubscriptionFailure.Busy -> OperationIssue(R.string.operation_busy)
            SubscriptionFailure.Unavailable -> OperationIssue(R.string.operation_room_unavailable)
            is SubscriptionFailure.Other -> fromCore(failure.message, R.string.operation_failed)
        }

        // Some core operations still return strings. Match only the known core messages
        // and TeamSpeak error names. Preserve an unknown core response for troubleshooting.
        fun fromCore(message: String, fallback: Int): OperationIssue {
            val permission = permissionResult.matchEntire(message)
            if (permission != null) return denied(permission.groupValues[1].toUIntOrNull())
            val moderationPermission = moderationPermissionResult.matchEntire(message)
            if (moderationPermission != null) return denied(moderationPermission.groupValues[1].toUIntOrNull())
            val protocol = ProtocolIssue.entries.firstOrNull { it.coreName == message }
            if (protocol != null) return rejected(protocol.code)
            val label = when (message) {
                "Connection interrupted", "Connection closed", "Client is not ready",
                "Currently not connected", "Connection does not exist anymore" -> R.string.operation_interrupted
                "Server denied permission", "You lack permission to poke this member." -> R.string.operation_permission_denied
                "You lack permission to send this message." -> R.string.chat_send_permission_denied
                "Your current room has changed." -> R.string.operation_room_changed
                "Member changed rooms" -> R.string.operation_member_changed_rooms
                "Permission request timed out" -> R.string.operation_not_confirmed
                "Member is no longer available", "The recipient is no longer available." -> R.string.member_unavailable
                "The server did not allow this nickname change." -> R.string.operation_permission_denied
                "Room change timed out" -> R.string.operation_join_not_confirmed
                "No confirmation. Check the room list before retrying." -> R.string.operation_room_not_confirmed
                "Unable to queue the room change.", "Unable to queue the message." -> R.string.operation_busy
                "Room is unavailable." -> R.string.operation_room_unavailable
                "The parent room is unavailable." -> R.string.operation_parent_unavailable
                "The selected room position is unavailable." -> R.string.operation_position_unavailable
                "A room cannot be moved inside itself." -> R.string.operation_room_own_parent
                "The member is already in this room." -> R.string.operation_member_already_in_room
                "Enter a room name." -> R.string.operation_room_name_required
                "Enter a single-line topic of up to 255 UTF-8 bytes." -> R.string.operation_invalid_topic
                "Enter a whole number from 0 to 2,147,483,647." -> R.string.operation_invalid_capacity
                else -> return OperationIssue(fallback, details = message.take(240))
            }
            return OperationIssue(label)
        }

        private fun denied(permission: UInt?) = OperationIssue(R.string.operation_permission_denied, permission = permission)

        private fun rejected(code: UInt): OperationIssue {
            if (code == 0x0a08u) return OperationIssue(R.string.operation_permission_denied, serverCode = code)
            val label = ProtocolIssue.entries.firstOrNull { it.code == code }?.label ?: R.string.operation_server_rejected
            return OperationIssue(label, serverCode = code)
        }
    }
}

// TeamSpeak declarations in tsproto-structs/declarations/Errors.csv.
private enum class ProtocolIssue(val coreName: String, val code: UInt, val label: Int) {
    CLIENT_INVALID_ID("ClientInvalidId", 0x0200u, R.string.member_unavailable),
    CLIENT_IS_FLOODING("ClientIsFlooding", 0x020cu, R.string.operation_rate_limited),
    ROOM_INVALID_ID("ChannelInvalidId", 0x0300u, R.string.operation_room_unavailable),
    ROOM_ALREADY_IN("ChannelAlreadyIn", 0x0302u, R.string.operation_member_already_in_room),
    ROOM_NAME_IN_USE("ChannelNameInuse", 0x0303u, R.string.operation_room_name_in_use),
    ROOM_NOT_EMPTY("ChannelNotEmpty", 0x0304u, R.string.operation_room_not_empty),
    ROOM_DELETE_DEFAULT("ChannelCanNotDeleteDefault", 0x0305u, R.string.operation_delete_default_room),
    ROOM_DEFAULT_PERMANENT("ChannelDefaultRequirePermanent", 0x0306u, R.string.operation_default_room_permanent),
    ROOM_PARENT_PERMANENT("ChannelParentNotPermanent", 0x0308u, R.string.operation_parent_not_permanent),
    ROOM_FULL("ChannelMaxclientsReached", 0x0309u, R.string.operation_room_full),
    ROOM_FAMILY_FULL("ChannelMaxfamilyReached", 0x030au, R.string.operation_room_full),
    ROOM_INVALID_ORDER("ChannelInvalidOrder", 0x030bu, R.string.operation_position_unavailable),
    ROOM_INVALID_PASSWORD("ChannelInvalidPassword", 0x030du, R.string.connection_room_password),
    ROOM_PRIVATE("ChannelIsPrivateChannel", 0x030eu, R.string.operation_private_room),
}
