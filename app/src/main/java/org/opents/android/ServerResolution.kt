package org.opents.android

import android.annotation.SuppressLint
import android.net.DnsResolver
import android.os.Build
import android.os.CancellationSignal
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder
import java.net.Inet6Address
import kotlin.coroutines.resume

private const val TYPE_SRV = 33

internal suspend fun androidServerAddress(address: String): String {
    val host = address.substringBefore(':')
    val explicitPort = address.substringAfter(':', "").toIntOrNull()
    if (!Regex("[A-Za-z0-9._-]+").matches(host) ||
        host.all { it.isDigit() || it == '.' } ||
        (!host.contains('.') && !host.equals("localhost", true)) ||
        (':' in address && explicitPort !in 1..65535)
    ) return address

    val service = if (explicitPort == null && Build.VERSION.SDK_INT >= 29) {
        withTimeoutOrNull(2_500) { queryService("_ts3._udp.${host.trimEnd('.')}") }
    } else null
    val port = explicitPort ?: service?.port ?: return address
    val target = service?.target ?: host
    return withContext(Dispatchers.IO) {
        // Preserve the original address for tsclientlib's fallback if Android DNS cannot resolve it.
        val results = runCatching { InetAddress.getAllByName(target) }.getOrElse { return@withContext address }
        val ip = results.firstOrNull { it !is Inet6Address } ?: results.firstOrNull() ?: return@withContext address
        if (ip is Inet6Address) "[${ip.hostAddress}]:$port" else "${ip.hostAddress}:$port"
    }
}

// A multi-word nickname cannot fall back to DNS. Keep single-label hosts on the
// shared resolver, since they may be valid local DNS names even after a lookup miss.
internal suspend fun isMissingServerNickname(
    address: String,
    lookupStatus: suspend (String) -> Int = ::nicknameLookupStatus,
): Boolean {
    if ('.' in address || address.none(Char::isWhitespace)) return false
    return try {
        lookupStatus(address) == HttpURLConnection.HTTP_NOT_FOUND
    } catch (_: IOException) {
        false
    }
}

private suspend fun nicknameLookupStatus(address: String): Int = withContext(Dispatchers.IO) {
    val encoded = URLEncoder.encode(address, Charsets.UTF_8.name())
    val connection = URL("https://named.myteamspeak.com/lookup?name=$encoded").openConnection() as HttpURLConnection
    connection.connectTimeout = 3_000
    connection.readTimeout = 3_000
    try {
        connection.responseCode
    } finally {
        connection.disconnect()
    }
}

// The named raw query accepts DNS record numbers beyond the address-query constants.
@SuppressLint("WrongConstant")
@RequiresApi(29)
private suspend fun queryService(name: String): DnsService? = suspendCancellableCoroutine { continuation ->
    val cancel = CancellationSignal()
    continuation.invokeOnCancellation { cancel.cancel() }
    try {
        DnsResolver.getInstance().rawQuery(
            null, name, DnsResolver.CLASS_IN, TYPE_SRV, DnsResolver.FLAG_EMPTY,
            { it.run() }, cancel, object : DnsResolver.Callback<ByteArray> {
                override fun onAnswer(answer: ByteArray, rcode: Int) {
                    continuation.resume(
                        if (rcode == 0) parseDnsServices(answer).minByOrNull { it.priority } else null,
                    )
                }

                override fun onError(error: DnsResolver.DnsException) {
                    continuation.resume(null)
                }
            },
        )
    } catch (_: RuntimeException) {
        continuation.resume(null)
    }
}

internal data class DnsService(val priority: Int, val port: Int, val target: String)

internal fun parseDnsServices(packet: ByteArray): List<DnsService> = runCatching {
    fun byte(offset: Int) = packet[offset].toInt() and 0xff
    fun short(offset: Int) = (byte(offset) shl 8) or byte(offset + 1)

    fun name(offset: Int): Pair<String, Int> {
        var cursor = offset
        var end: Int? = null
        val labels = mutableListOf<String>()
        val pointers = mutableSetOf<Int>()
        var size = 0
        while (true) {
            val length = byte(cursor++)
            if (length == 0) return labels.joinToString(".") to (end ?: cursor)
            if (length and 0xc0 == 0xc0) {
                val pointer = ((length and 0x3f) shl 8) or byte(cursor++)
                require(pointers.add(pointer) && pointers.size <= 64)
                if (end == null) end = cursor
                cursor = pointer
            } else {
                require(length <= 63)
                size += length + 1
                require(size <= 255)
                labels.add(String(packet, cursor, length, Charsets.US_ASCII))
                cursor += length
            }
        }
    }

    var cursor = 12
    repeat(short(4)) {
        cursor = name(cursor).second + 4
        require(cursor <= packet.size)
    }
    buildList {
        repeat(short(6)) {
            cursor = name(cursor).second
            val type = short(cursor)
            val recordClass = short(cursor + 2)
            val length = short(cursor + 8)
            val data = cursor + 10
            cursor = data + length
            require(cursor <= packet.size)
            if (type == TYPE_SRV && recordClass == 1 && length >= 7) {
                val (server, end) = name(data + 6)
                val port = short(data + 4)
                require(end <= cursor)
                if (server.isNotEmpty() && port > 0) add(DnsService(short(data), port, server))
            }
        }
    }
}.getOrDefault(emptyList())
