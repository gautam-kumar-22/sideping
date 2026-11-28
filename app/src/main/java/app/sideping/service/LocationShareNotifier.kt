package app.sideping.service

import android.annotation.SuppressLint
import android.content.Context
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.sideping.core.contacts.ContactRepository
import app.sideping.core.location.LocationSharing
import app.sideping.core.location.StartedShare
import app.sideping.core.settings.SettingsRepository
import app.sideping.core.settings.UserStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Date
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Tells the user when a contact starts sharing their location with them (once per share, not on
 * each update), and removes the notice when the share stops. Respects notification permission,
 * channel settings and Busy. The location itself is never put in the notification.
 */
@Singleton
class LocationShareNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sharing: LocationSharing,
    private val contacts: ContactRepository,
    private val settings: SettingsRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var started = false

    fun start() {
        if (started) return
        started = true
        scope.launch { sharing.sharesStarted.collect { post(it) } }
        scope.launch {
            sharing.sharesStopped.collect { NotificationManagerCompat.from(context).cancel(tag(it), Notifications.ID_LOCATION) }
        }
    }

    @SuppressLint("MissingPermission") // Checked by Notifications.canPost; revocation is caught.
    private suspend fun post(share: StartedShare) {
        if (!Notifications.canPost(context)) return
        if (settings.settings.first().status == UserStatus.BUSY) return
        val name = contacts.get(share.sender)?.username ?: "A contact"
        val until = DateFormat.getTimeFormat(context).format(Date(share.until))
        val text = "Until $until. Open the Location tab to see how far away they are and in which direction."
        val notification = NotificationCompat.Builder(context, Notifications.CHANNEL_LOCATION)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("$name is sharing their location with you")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setAutoCancel(true)
            .setTimeoutAfter((share.until - System.currentTimeMillis()).coerceAtLeast(60_000))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(context, Notifications.CHANNEL_LOCATION)
                    .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                    .setContentTitle("A contact is sharing their location")
                    .build(),
            )
            .setContentIntent(Notifications.openAppIntent(context, requestCode = REQUEST_CODE, map = true))
            .build()
        try {
            NotificationManagerCompat.from(context).notify(tag(share.sender), Notifications.ID_LOCATION, notification)
        } catch (_: SecurityException) {
            // Notification permission revoked.
        }
    }

    private fun tag(sender: String) = "location:$sender"

    private companion object {
        const val REQUEST_CODE = 0x50000
    }
}
