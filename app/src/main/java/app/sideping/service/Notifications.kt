package app.sideping.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import app.sideping.MainActivity

object Notifications {
    const val CHANNEL_REACHABLE = "reachable"
    const val CHANNEL_MESSAGES = "messages"
    const val CHANNEL_SOS = "sos"
    const val CHANNEL_REQUESTS = "requests"
    const val CHANNEL_LOCATION = "location"
    const val ID_REACHABLE = 1
    const val ID_REQUEST = 3
    const val ID_LOCATION = 4

    fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_REACHABLE, "Staying reachable", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while SidePing looks for phones and relays in the background"
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_SOS, "SOS alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Emergency alerts from your SidePing contacts"
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_REQUESTS, "Connection requests", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Someone nearby wants to connect while SidePing is in the background"
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_LOCATION, "Shared locations", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "A contact started sharing their location with you"
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_MESSAGES, "Messages", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "New messages"
            },
        )
    }

    fun canPost(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun openAppIntent(
        context: Context,
        chatWith: String? = null,
        requestCode: Int = 0,
        group: String? = null,
        sos: Boolean = false,
        available: Boolean = false,
        map: Boolean = false,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            chatWith?.let { putExtra(MainActivity.EXTRA_OPEN_CHAT, it) }
            group?.let { putExtra(MainActivity.EXTRA_OPEN_GROUP, it) }
            if (sos) putExtra(MainActivity.EXTRA_OPEN_SOS, true)
            if (available) putExtra(MainActivity.EXTRA_OPEN_AVAILABLE, true)
            if (map) putExtra(MainActivity.EXTRA_OPEN_MAP, true)
        }
        return PendingIntent.getActivity(context, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
