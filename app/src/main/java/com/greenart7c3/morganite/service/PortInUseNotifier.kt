package com.greenart7c3.morganite.service

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.greenart7c3.morganite.MainActivity
import com.greenart7c3.morganite.Morganite
import com.greenart7c3.morganite.PORT_IN_USE_CHANNEL_ID
import com.greenart7c3.morganite.R
import com.greenart7c3.morganite.logs.MorganiteLog

interface PortInUseNotifier {
    fun notify(port: Int, notificationId: Int)
    fun cancel(notificationId: Int)
}

class AndroidPortInUseNotifier(
    private val context: Context,
) : PortInUseNotifier {
    @Suppress("MissingPermission")
    override fun notify(port: Int, notificationId: Int) {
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

    override fun cancel(notificationId: Int) {
        NotificationManagerCompat.from(context).cancel(notificationId)
    }
}
