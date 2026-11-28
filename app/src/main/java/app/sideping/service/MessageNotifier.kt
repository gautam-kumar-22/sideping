package app.sideping.service

import android.annotation.SuppressLint
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import app.sideping.core.contacts.ContactRepository
import app.sideping.core.groups.GroupMessaging
import app.sideping.core.sos.SosMessaging
import app.sideping.core.sos.SosNotice
import app.sideping.core.messaging.IncomingNotice
import app.sideping.core.messaging.MessagingEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Posts a notification for each new incoming message unless that chat is on screen.
 * On the lock screen only "New message" is shown (VISIBILITY_PRIVATE with a public version).
 */
@Singleton
class MessageNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: MessagingEngine,
    private val contacts: ContactRepository,
    private val visibleChat: VisibleChat,
    private val groups: GroupMessaging,
    private val sos: SosMessaging,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun start() {
        scope.launch { engine.newIncoming.collect { notify(it) } }
        scope.launch { sos.notices.collect { postSos(it) } }
        scope.launch {
            groups.notices.collect { n ->
                post(groupKey(n.groupId), n.groupName, "${n.senderName}: ${n.body}", Notifications.openAppIntent(context, group = n.groupId, requestCode = groupKey(n.groupId).hashCode()))
            }
        }
    }

    fun clear(peer: String) = NotificationManagerCompat.from(context).cancel(TAG, notificationId(peer))

    private suspend fun notify(notice: IncomingNotice) {
        val name = contacts.get(notice.peer)?.username ?: "SidePing"
        post(notice.peer, name, notice.body, Notifications.openAppIntent(context, notice.peer, notificationId(notice.peer)))
    }

    @SuppressLint("MissingPermission") // Checked by Notifications.canPost; revocation is caught.
    private suspend fun post(key: String, title: String, text: String, intent: android.app.PendingIntent) {
        val foreground = withContext(Dispatchers.Main) {
            ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        if (foreground && visibleChat.peer.value == key) return
        if (!Notifications.canPost(context)) return
        val public = NotificationCompat.Builder(context, Notifications.CHANNEL_MESSAGES)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle("New message")
            .build()
        val notification = NotificationCompat.Builder(context, Notifications.CHANNEL_MESSAGES)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(intent)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(TAG, notificationId(key), notification)
        } catch (_: SecurityException) {
            // Permission revoked between the check and the call.
        }
    }

    /** SOS alerts always notify (even with the app open) on the high-priority SOS channel. */
    @SuppressLint("MissingPermission") // Checked by Notifications.canPost; revocation is caught.
    private fun postSos(n: SosNotice) {
        if (!Notifications.canPost(context)) return
        val title = if (n.cancelled) "${n.senderName} is safe" else "SOS from ${n.senderName}"
        val text = when {
            n.cancelled -> "They cancelled their SOS."
            n.note.isNotBlank() -> n.note + if (n.hasLocation) " · location shared" else ""
            n.hasLocation -> "Location shared. Open SidePing to see it."
            else -> "Open SidePing for details."
        }
        val public = NotificationCompat.Builder(context, Notifications.CHANNEL_SOS)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(if (n.cancelled) "SOS cancelled" else "SOS alert from a contact")
            .build()
        val notification = NotificationCompat.Builder(context, Notifications.CHANNEL_SOS)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(if (n.cancelled) NotificationCompat.CATEGORY_STATUS else NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setAutoCancel(true)
            .setContentIntent(Notifications.openAppIntent(context, requestCode = SOS_ID, sos = true))
            .build()
        try {
            NotificationManagerCompat.from(context).notify(SOS_TAG, n.alertId.hashCode(), notification)
        } catch (_: SecurityException) {
        }
    }

    fun clearSos() {
        // Only SOS notifications use SOS_TAG; cancel them all when the SOS screen is opened.
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        manager.activeNotifications.filter { it.tag == SOS_TAG }.forEach { manager.cancel(it.tag, it.id) }
    }

    private fun notificationId(peer: String) = peer.hashCode()

    companion object {
        private const val TAG = "message"
        private const val SOS_TAG = "sos"
        private const val SOS_ID = 7
        fun groupKey(groupId: String) = "group:$groupId"
    }
}
