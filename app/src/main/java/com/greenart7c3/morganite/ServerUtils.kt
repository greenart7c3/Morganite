package com.greenart7c3.morganite

import com.greenart7c3.morganite.logs.MorganiteLog
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.appendIfAbsent
import io.ktor.server.response.respond
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.net.BindException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Proxy
import java.net.ServerSocket
import java.net.SocketTimeoutException

internal const val PORT_IN_USE_CHANNEL_ID = "ServerErrorsChannel"
internal const val CACHE_PORT_IN_USE_NOTIFICATION_ID = 2
internal const val BLOSSOM_PORT_IN_USE_NOTIFICATION_ID = 3
internal const val COPY_BUFFER_SIZE = 64 * 1024
internal const val DEFAULT_CORS_METHODS = "GET, HEAD, PUT, DELETE"

private val HEX_DIGITS = "0123456789abcdef".toCharArray()
private val NAT64_PREFIX = byteArrayOf(0, 0x64, 0xff.toByte(), 0x9b.toByte(), 0, 0, 0, 0, 0, 0, 0, 0)

internal class SizeLimitExceededException(val limit: Long) : IOException("Larger than $limit bytes")

internal class BlockedAddressException(address: InetAddress) : IOException("Refusing to fetch from non-public address $address")

internal fun InetAddress.isNonPublic(): Boolean {
    if (isLocalOrMulticast()) return true
    val bytes = address
    return when (this) {
        is Inet4Address -> isNonPublicIpv4(bytes)
        is Inet6Address -> isNonPublicIpv6(bytes)
        else -> false
    }
}

private fun InetAddress.isLocalOrMulticast(): Boolean {
    val isHostLocal = isAnyLocalAddress || isLoopbackAddress || isLinkLocalAddress
    return isHostLocal || isSiteLocalAddress || isMulticastAddress
}

private fun isNonPublicIpv6(bytes: ByteArray): Boolean {
    val first = bytes[0].toInt() and 0xff
    val isUniqueLocal = (first and 0xfe) == 0xfc
    val carriesIpv4 = bytes.copyOfRange(0, 10).all { it == 0.toByte() } ||
        bytes.copyOfRange(0, 12).contentEquals(NAT64_PREFIX)
    return isUniqueLocal || (carriesIpv4 && isNonPublicIpv4(bytes.copyOfRange(12, 16)))
}

private fun isNonPublicIpv4(bytes: ByteArray): Boolean {
    val a = bytes[0].toInt() and 0xff
    val b = bytes[1].toInt() and 0xff
    val c = bytes[2].toInt() and 0xff
    return isPrivateOrLoopbackIpv4(a, b) || isReservedIpv4(a, b, c)
}

private fun isPrivateOrLoopbackIpv4(a: Int, b: Int): Boolean = a == 0 ||
    a == 10 ||
    a == 127 ||
    (a == 100 && b in 64..127) ||
    (a == 169 && b == 254) ||
    (a == 172 && b in 16..31) ||
    (a == 192 && b == 168)

private fun isReservedIpv4(a: Int, b: Int, c: Int): Boolean = (a == 192 && b == 0 && c == 0) ||
    (a == 198 && (b == 18 || b == 19)) ||
    a >= 224

internal object PrivateAddressGuard : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val route = chain.connection()?.route()
        if (route != null && route.proxy.type() == Proxy.Type.DIRECT) {
            val address = route.socketAddress.address
            if (address != null && address.isNonPublic()) throw BlockedAddressException(address)
        }
        return chain.proceed(chain.request())
    }
}

internal fun ByteArray.toHex(): String {
    val out = CharArray(size * 2)
    for (i in indices) {
        val b = this[i].toInt() and 0xff
        out[i * 2] = HEX_DIGITS[b ushr 4]
        out[i * 2 + 1] = HEX_DIGITS[b and 0x0f]
    }
    return String(out)
}

internal fun Throwable.isTimeout(): Boolean {
    var t: Throwable? = this
    while (t != null) {
        if (t is SocketTimeoutException || t::class.java.simpleName == "StreamTimeoutException") return true
        t = t.cause
    }
    return false
}

internal fun canBindPort(port: Int): Boolean = try {
    ServerSocket().use { serverSocket ->
        serverSocket.bind(InetSocketAddress("0.0.0.0", port))
    }
    true
} catch (e: BindException) {
    MorganiteLog.e(Morganite.TAG, "Cannot bind port $port: ${e.message}")
    false
}

internal fun ApplicationCall.applyCorsHeaders(methods: String = DEFAULT_CORS_METHODS) {
    response.headers.appendIfAbsent("Access-Control-Allow-Origin", "*")
    response.headers.appendIfAbsent("Access-Control-Allow-Methods", methods)
    response.headers.appendIfAbsent("Access-Control-Allow-Headers", "Authorization, *")
    response.headers.appendIfAbsent("Access-Control-Expose-Headers", "Allow, X-Reason, *")
    response.headers.appendIfAbsent("Access-Control-Max-Age", "86400")
}

internal suspend fun ApplicationCall.respondOptions(methods: String) {
    response.headers.appendIfAbsent(HttpHeaders.Allow, methods)
    applyCorsHeaders(methods)
    respond(HttpStatusCode.NoContent)
}

internal fun localIpv4Address(): String? = try {
    NetworkInterface.getNetworkInterfaces()
        ?.asSequence()
        ?.filter { it.isUp && !it.isLoopback }
        ?.flatMap { it.inetAddresses.asSequence() }
        ?.filterIsInstance<Inet4Address>()
        ?.firstOrNull { !it.isLoopbackAddress }
        ?.hostAddress
} catch (e: Exception) {
    MorganiteLog.w(Morganite.TAG, "Could not determine local IP address", e)
    null
}
