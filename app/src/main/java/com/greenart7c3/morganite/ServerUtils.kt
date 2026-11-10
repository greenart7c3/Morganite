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
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.appendIfAbsent
import java.net.BindException
import java.net.InetSocketAddress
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
internal fun ApplicationCall.applyCorsHeaders() {
    response.headers.appendIfAbsent("Access-Control-Allow-Origin", "*")
    response.headers.appendIfAbsent("Access-Control-Allow-Methods", "GET, HEAD, PUT, DELETE")
    response.headers.appendIfAbsent("Access-Control-Allow-Headers", "Authorization, *")
    response.headers.appendIfAbsent("Access-Control-Max-Age", "86400")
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
