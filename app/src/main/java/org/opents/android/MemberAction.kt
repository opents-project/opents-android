package org.opents.android

import uniffi.opents_core.MemberModeration
import uniffi.opents_core.RoomChange

internal sealed interface MemberAction {
    data class Move(val destination: ULong) : MemberAction
    sealed class Moderation(val operation: MemberModeration) : MemberAction
    data object KickRoom : Moderation(MemberModeration.KICK_ROOM)
    data object KickServer : Moderation(MemberModeration.KICK_SERVER)
    data object BanOneHour : Moderation(MemberModeration.BAN_ONE_HOUR)

    // Keep the confirmed source and connection generation even if the room tree refreshes.
    suspend fun send(target: MemberGroupTarget): OperationIssue? {
        val state = target.session.snapshot()
        if (target.memberIn(state)?.isSelf != false) return OperationIssue(R.string.member_unavailable)
        val failure = when (this) {
            is Move -> {
                if (destination == target.roomId) return OperationIssue(R.string.operation_member_already_in_room)
                if (state.rooms.none { it.id == destination }) return OperationIssue(R.string.operation_room_unavailable)
                target.session.changeRoom(
                    RoomChange.MoveMember(target.clientId, target.databaseId, target.roomId, destination),
                    target.generation,
                )
            }
            is Moderation -> target.session.moderateMember(
                operation, target.clientId, target.databaseId, target.roomId, target.generation,
            )
        }
        return failure?.let { OperationIssue.fromCore(it, R.string.operation_failed) }
    }
}
