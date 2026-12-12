package org.opents.android

import java.net.URI
import java.net.URLDecoder

internal data class ServerInvite(val login: Login, val privilegeKey: String?)

internal val String.requiresInviteParsing: Boolean
    get() = contains("://") || contains('?') || contains('#') || contains('@') ||
        trimStart().startsWith("ts3server:", true) || trimStart().startsWith("tsserver:", true)

/** Resolve the link before either connecting or creating a bookmark. Only the former keeps the token. */
internal fun Login.resolvedConnection(defaultNickname: String = ""): ServerInvite? {
    val address = address.trim()
    if (address.isEmpty()) return null
    if (!address.requiresInviteParsing) return ServerInvite(copy(address = address), null)
    val invite = parseServerInvite(address) ?: return null
    return invite.copy(login = invite.login.copy(
        nickname = invite.login.nickname.ifBlank { nickname.ifBlank { defaultNickname } },
        identityUid = identityUid,
    ))
}

// Credentials hidden by the collapsed connection options must not follow an edited endpoint.
internal fun Login.withEditedAddress(value: String): Login =
    if (address.isBlank() || address.trim() == value.trim()) copy(address = value)
    else copy(address = value, password = "", roomPassword = "")

private val inviteFields = setOf("port", "nickname", "password", "channel", "cid", "channelpassword", "token")
private val hostPattern = Regex("[A-Za-z0-9._-]+")
private val numberPattern = Regex("[0-9]+")

internal fun parseServerInvite(value: String): ServerInvite? = runCatching {
    val uri = URI(value.trim())
    require(uri.scheme?.lowercase() in setOf("ts3server", "tsserver"))
    require(uri.rawUserInfo == null && uri.rawFragment == null)
    val authority = checkNotNull(uri.rawAuthority)
    require(!authority.endsWith(':'))
    val literal = uri.host
    val host = if (literal?.startsWith("[") == true) literal else authority.substringBefore(':')
    require(host.startsWith("[") || hostPattern.matches(host))
    val authorityPort = if (host == authority) null else authority.removePrefix(host).removePrefix(":")
    if (authorityPort != null) require(authorityPort.matches(numberPattern) && authorityPort.toInt() in 1..65535)
    val fields = mutableMapOf<String, String>()
    uri.rawQuery?.split('&')?.forEach { entry ->
        val key = decode(entry.substringBefore('=')).lowercase()
        if (key in inviteFields) {
            val field = decode(entry.substringAfter('=', ""))
            require(key !in fields && field.none(Char::isISOControl))
            fields[key] = field
        }
    }
    val port = fields["port"] ?: authorityPort
    if (port != null) require(port.matches(numberPattern) && port.toInt() in 1..65535)
    val room = fields["cid"]?.let {
        require(it.matches(numberPattern))
        val id = it.toULong()
        require(id != 0uL)
        "/$id"
    } ?: fields["channel"] ?: uri.path.orEmpty().removePrefix("/")
    require(room.none(Char::isISOControl))
    val key = fields["token"]?.ifEmpty { null }
    if (key != null) require(key.none(Char::isWhitespace))
    val login = Login(
        address = if (port == null) host else "$host:$port",
        nickname = fields["nickname"].orEmpty(),
        password = fields["password"].orEmpty(),
        room = room,
        roomPassword = if (room.isEmpty()) "" else fields["channelpassword"].orEmpty(),
    )
    ServerInvite(login, key)
}.getOrNull()

internal fun serverInviteUrl(address: String, room: ULong? = null): String? {
    val trimmed = address.trim()
    val authority = if (trimmed.count { it == ':' } > 1 && !trimmed.startsWith("[")) {
        "[$trimmed]"
    } else trimmed
    val url = "ts3server://$authority" + if (room != null) "?cid=$room" else ""
    val uri = runCatching { URI(url) }.getOrNull()
    if (uri?.rawAuthority != authority || !uri.rawPath.isNullOrEmpty()) return null
    return url.takeIf { parseServerInvite(it) != null }
}

internal fun uniffi.opents_core.Snapshot.roomInviteTarget(visibleRoom: ULong?): ULong? {
    if (reconnecting || currentRoom == null) return null
    val target = visibleRoom ?: currentRoom
    return target.takeIf { rooms.any { room -> room.id == it } }
}

private fun decode(value: String) = URLDecoder.decode(value.replace("+", "%2B"), Charsets.UTF_8.name())
