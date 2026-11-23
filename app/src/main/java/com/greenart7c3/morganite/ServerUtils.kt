package com.greenart7c3.morganite

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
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
import java.net.Proxy
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.SocketTimeoutException

// Notification channel shared by both servers' port-in-use errors.
internal const val PORT_IN_USE_CHANNEL_ID = "ServerErrorsChannel"

// Notification identifiers for the port-in-use errors, one per server.
internal const val CACHE_PORT_IN_USE_NOTIFICATION_ID = 2
internal const val BLOSSOM_PORT_IN_USE_NOTIFICATION_ID = 3

// Downloads and uploads are copied (and hashed) in chunks of this size. The old
// 8 KiB buffer meant ~8x more loop iterations, stream syscalls and digest calls
// per blob than necessary, which is CPU time (battery) spent per megabyte.
internal const val COPY_BUFFER_SIZE = 64 * 1024

private val HEX_DIGITS = "0123456789abcdef".toCharArray()

/**
 * A body or download was larger than the server is willing (or has room) to
 * store. Thrown while streaming, so the copy stops instead of filling the disk.
 */
internal class SizeLimitExceededException(val limit: Long) : IOException("Larger than $limit bytes")

/** A mirror fetch reached an address on the device or the local network (SSRF guard). */
internal class BlockedAddressException(address: InetAddress) : IOException("Refusing to fetch from non-public address $address")

/**
 * True for addresses a server-side fetch must not reach (BUD-04 security
 * considerations): this device, the LAN, link-local (cloud metadata), carrier NAT,
 * multicast and reserved ranges, for IPv4 and IPv6.
 */
internal fun InetAddress.isNonPublic(): Boolean {
    if (isAnyLocalAddress || isLoopbackAddress || isLinkLocalAddress || isSiteLocalAddress || isMulticastAddress) {
        return true
    }
    val bytes = address
    return when (this) {
        is Inet4Address -> isNonPublicIpv4(bytes)
        is Inet6Address -> {
            val first = bytes[0].toInt() and 0xff
            when {
                // fc00::/7 unique local addresses.
                (first and 0xfe) == 0xfc -> true
                // ::ffff:a.b.c.d (mapped), ::a.b.c.d (compatible) and 64:ff9b::/96
                // (NAT64) carry an IPv4 address in their last four bytes.
                bytes.copyOfRange(0, 10).all { it == 0.toByte() } ||
                    (bytes.copyOfRange(0, 12).contentEquals(NAT64_PREFIX)) ->
                    isNonPublicIpv4(bytes.copyOfRange(12, 16))
                else -> false
            }
        }
        else -> false
    }
}

private val NAT64_PREFIX = byteArrayOf(0, 0x64, 0xff.toByte(), 0x9b.toByte(), 0, 0, 0, 0, 0, 0, 0, 0)

private fun isNonPublicIpv4(bytes: ByteArray): Boolean {
    val a = bytes[0].toInt() and 0xff
    val b = bytes[1].toInt() and 0xff
    val c = bytes[2].toInt() and 0xff
    return a == 0 || // 0.0.0.0/8 "this network"
        a == 10 ||
        a == 127 ||
        (a == 100 && b in 64..127) || // 100.64.0.0/10 carrier-grade NAT
        (a == 169 && b == 254) ||
        (a == 172 && b in 16..31) ||
        (a == 192 && b == 168) ||
        (a == 192 && b == 0 && c == 0) || // 192.0.0.0/24 protocol assignments
        (a == 198 && (b == 18 || b == 19)) || // 198.18.0.0/15 benchmarking
        a >= 224 // multicast, reserved and broadcast
}

/**
 * OkHttp network interceptor that refuses to talk to [isNonPublic] addresses. As a
 * network interceptor it sees the address actually connected to, after DNS and on
 * every redirect hop, so DNS rebinding and redirects cannot get around it. Calls
 * through a proxy (Tor) are skipped: the peer is then the local SOCKS proxy, and
 * the destination is resolved by the proxy, not on this device's network.
 */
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

/**
 * True when this failure (or any of its causes) is a timeout. OkHttp surfaces its
 * connect/read/call timeouts as [SocketTimeoutException]; HTTP/2 stream timeouts
 * come from OkHttp's internal StreamTimeoutException.
 */
internal fun Throwable.isTimeout(): Boolean {
    var t: Throwable? = this
    while (t != null) {
        if (t is SocketTimeoutException) return true
        if (t::class.java.simpleName == "StreamTimeoutException") return true
        t = t.cause
    }
    return false
}

/**
 * Binds and immediately releases [port] to check whether it is free. The probe
 * socket uses the JVM defaults (no SO_REUSEADDR), so a successful bind means the
 * port is actually available for the engine to listen on.
 */
internal fun canBindPort(port: Int): Boolean = try {
    ServerSocket().use { serverSocket ->
        serverSocket.bind(InetSocketAddress("0.0.0.0", port))
    }
    true
} catch (e: BindException) {
    MorganiteLog.e(Morganite.TAG, "Cannot bind port $port: ${e.message}")
    false
}

/**
 * The servers can also be started from the background (app startup revives them
 * through the foreground service), where no dialog is visible — so the
 * port-in-use error is surfaced as a notification as well. Tapping it opens the
 * app; it is cancelled once a later start attempt succeeds or the dialog is
 * dismissed.
 */
@Suppress("MissingPermission")
internal fun notifyPortInUse(port: Int, notificationId: Int) {
    val context = Morganite.instance
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
        MorganiteLog.w(Morganite.TAG, "Missing POST_NOTIFICATIONS permission, skipping port-in-use notification")
        return
    }

    val notificationManager = NotificationManagerCompat.from(context)
    val channel = NotificationChannelCompat.Builder(PORT_IN_USE_CHANNEL_ID, NotificationManager.IMPORTANCE_DEFAULT)
        .setName(context.getString(R.string.port_in_use_channel))
        .build()
    notificationManager.createNotificationChannel(channel)

    val intent = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
    }
    val pendingIntent = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    val message = context.getString(R.string.port_in_use_message, port)
    val notification = NotificationCompat.Builder(context, PORT_IN_USE_CHANNEL_ID)
        .setContentTitle(context.getString(R.string.port_in_use_title))
        .setContentText(message)
        .setStyle(NotificationCompat.BigTextStyle().bigText(message))
        .setSmallIcon(R.mipmap.ic_launcher)
        .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        .setContentIntent(pendingIntent)
        .setAutoCancel(true)
        .build()
    notificationManager.notify(notificationId, notification)
}

internal fun cancelPortInUseNotification(notificationId: Int) {
    NotificationManagerCompat.from(Morganite.instance).cancel(notificationId)
}

/**
 * Blossom clients are web apps as often as native ones, so every response of the
 * Blossom server carries CORS headers (BUD-01 requires the preflight answers).
 */
internal fun ApplicationCall.applyCorsHeaders(methods: String = DEFAULT_CORS_METHODS) {
    response.headers.appendIfAbsent("Access-Control-Allow-Origin", "*")
    response.headers.appendIfAbsent("Access-Control-Allow-Methods", methods)
    response.headers.appendIfAbsent("Access-Control-Allow-Headers", "Authorization, *")
    // Browsers hide response headers from scripts unless exposed: `Allow` is
    // needed for BUD-01 feature discovery and `X-Reason` to show errors.
    response.headers.appendIfAbsent("Access-Control-Expose-Headers", "Allow, X-Reason, *")
    response.headers.appendIfAbsent("Access-Control-Max-Age", "86400")
}

internal const val DEFAULT_CORS_METHODS = "GET, HEAD, PUT, DELETE"

/**
 * BUD-01 feature discovery: an `OPTIONS` answer for one endpoint, listing exactly
 * the [methods] it supports (OPTIONS included) in both `Allow` and
 * `Access-Control-Allow-Methods`, with no body.
 */
internal suspend fun ApplicationCall.respondOptions(methods: String) {
    response.headers.appendIfAbsent(HttpHeaders.Allow, methods)
    applyCorsHeaders(methods)
    respond(HttpStatusCode.NoContent)
}

/**
 * First non-loopback IPv4 address of the device, so the UI can tell the user at
 * which LAN address the server is reachable. Returns null when offline.
 */
internal fun localIpv4Address(): String? = try {
    NetworkInterface.getNetworkInterfaces()
        ?.asSequence()
        ?.filter { it.isUp && !it.isLoopback }
        ?.flatMap { it.inetAddresses.asSequence() }
        ?.filterIsInstance<java.net.Inet4Address>()
        ?.firstOrNull { !it.isLoopbackAddress }
        ?.hostAddress
} catch (e: Exception) {
    MorganiteLog.w(Morganite.TAG, "Could not determine local IP address", e)
    null
}
