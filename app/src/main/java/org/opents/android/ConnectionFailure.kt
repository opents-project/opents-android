package org.opents.android

internal const val HOST_MESSAGE_DISCONNECT = "The server ended the connection with a host message."

internal enum class ConnectionFailure(val title: Int, val advice: Int) {
    INVALID_INVITE(R.string.invalid_invite, R.string.connection_check_address),
    INVALID_ADDRESS(R.string.connection_invalid_address, R.string.connection_check_address),
    NICKNAME_NOT_FOUND(R.string.server_nickname_not_found, R.string.connection_check_address),
    UNRESOLVED(R.string.connection_unresolved, R.string.connection_check_address),
    HOST_MESSAGE(R.string.host_message, R.string.host_message_disconnected),
    SERVER_REFUSED(R.string.connection_refused, R.string.connection_contact_admin),
    TIMEOUT(R.string.connection_timeout, R.string.connection_check_network),
    SERVER_PASSWORD(R.string.connection_server_password, R.string.connection_edit_server_password),
    ROOM_PASSWORD(R.string.connection_room_password, R.string.connection_edit_room_password),
    NICKNAME_TOO_SHORT(R.string.connection_short_nickname, R.string.connection_lengthen_nickname),
    NICKNAME_IN_USE(R.string.connection_nickname_in_use, R.string.connection_edit_nickname),
    BANNED(R.string.connection_banned, R.string.connection_contact_admin),
    SERVER_UNAVAILABLE(R.string.connection_server_unavailable, R.string.connection_retry_later),
    ROOM_FULL(R.string.connection_room_full, R.string.connection_wait_for_slot),
    SERVER_FULL(R.string.connection_server_full, R.string.connection_wait_for_slot),
    IDENTITY_IN_USE(R.string.connection_identity_in_use, R.string.connection_edit_identity_in_use),
    IDENTITY_REJECTED(R.string.connection_identity_rejected, R.string.connection_edit_rejected_identity),
    IDENTITY_UNAVAILABLE(R.string.selected_identity_unavailable, R.string.connection_choose_available_identity),
    OTHER(R.string.connection_failed, R.string.connection_check_network);

    val canRetry: Boolean get() = this != INVALID_INVITE && this != NICKNAME_TOO_SHORT && this != BANNED

    val endedTitle: Int get() = when (this) {
        OTHER -> R.string.connection_session_error
        HOST_MESSAGE -> R.string.host_message_disconnected
        else -> title
    }

    companion object {
        fun fromCore(error: String, nickname: String = ""): ConnectionFailure {
            val code = error.lowercase().filter(Char::isLetter)
            return when {
                error == HOST_MESSAGE_DISCONNECT || error.startsWith("$HOST_MESSAGE_DISCONNECT\n") -> HOST_MESSAGE
                error.startsWith("Failed to resolve address: Invalid IP") ||
                    error.startsWith("Failed to resolve address: Failed to parse port:") -> INVALID_ADDRESS
                error.startsWith("Failed to connect to server at ") && error.endsWith(": []") -> UNRESOLVED
                error == "Server connection timed out" || error.contains("Connect(TsProto(Timeout(") -> TIMEOUT
                code.contains("connectfailedbanned") -> BANNED
                code.contains("channelmaxclientsreached") || code.contains("channelmaxfamilyreached") -> ROOM_FULL
                code.contains("serverisshuttingdown") || code.contains("serverisbooting") ||
                    code.contains("serverisnotrunning") -> SERVER_UNAVAILABLE
                code.contains("channelinvalidpassword") -> ROOM_PASSWORD
                code.contains("serverinvalidpassword") || code.contains("clientinvalidpassword") -> SERVER_PASSWORD
                error == "Server refused connection: ParameterInvalidSize" && nickname.hasShortNickname() -> NICKNAME_TOO_SHORT
                code.contains("clientnicknameinuse") -> NICKNAME_IN_USE
                code.contains("servermaxclientsreached") -> SERVER_FULL
                code.contains("clienttoomanyclonesconnected") -> IDENTITY_IN_USE
                code.contains("clientcouldnotvalidateidentity") || code.contains("identitylevelcorrupted") ||
                    error.startsWith("The server needs an identity of level ") ||
                    error.startsWith("The server requested an identity of level ") -> IDENTITY_REJECTED
                error.startsWith("Server refused connection: ") -> SERVER_REFUSED
                else -> OTHER
            }
        }
    }
}

// Only flag names that are short even when measured in UTF-8 bytes.
internal fun String.hasShortNickname(): Boolean = trim().toByteArray(Charsets.UTF_8).size in 1..2
