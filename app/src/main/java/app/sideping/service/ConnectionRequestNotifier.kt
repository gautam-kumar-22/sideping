package app.sideping.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.sideping.core.contacts.ContactRepository
import app.sideping.core.networking.NearbyPeer
import app.sideping.core.networking.PeerConnectionManager
import app.sideping.core.transport.ConnectionState
import app.sideping.core.settings.SettingsRepository
import app.sideping.core.settings.UserStatus
import kotlinx.coroutines.flow.first
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Which request notifications to post and cancel. Pure, so it can be unit tested. */
object RequestNotices {
    data class Plan(val post: List<NearbyPeer>, val cancel: Set<String>, val shown: Set<String>)

    fun plan(shown: Set<String>, peers: List<NearbyPeer>, appVisible: Boolean): Plan {
        val pending = peers.filter { it.incoming && it.state == ConnectionState.AWAITING_ACCEPTANCE }
        val pendingIds = pending.map { it.peerId }.toSet()
        // While the app is visible the Available tab shows requests, so no notifications.
        if (appVisible) return Plan(emptyList(), shown, emptySet())
        val post = pending.filter { it.peerId !in shown }
        return Plan(post, shown - pendingIds, (shown intersect pendingIds) + post.map { it.peerId })
    }
}

/**
 * Notifies incoming connection requests while SidePing is in the background (including while
 * only the "Stay reachable" service runs), with Accept and Decline actions. Accepting from the
 * lock screen asks the user to unlock first. Respects the user's notification permission and
 * channel settings; nothing is shown if notifications are off.
 */
@Singleton
class ConnectionRequestNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val manager: PeerConnectionManager,
    private val contacts: ContactRepository,
    private val visibility: AppVisibility,
    private val settings: SettingsRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var shown: Set<String> = emptySet()
    private var started = false

    fun start() {
        if (started) return
        started = true
        scope.launch {
            combine(manager.state, visibility.foreground) { s, visible -> s.peers to visible }.collect { (peers, visible) ->
                val plan = RequestNotices.plan(shown, peers, visible)
                shown = plan.shown
                plan.cancel.forEach { cancel(it) }
                plan.post.forEach { post(it) }
            }
        }
    }

    fun cancel(peerId: String) {
        NotificationManagerCompat.from(context).cancel(tag(peerId), Notifications.ID_REQUEST)
    }

    @SuppressLint("MissingPermission") // Checked by Notifications.canPost; revocation is caught.
    private suspend fun post(peer: NearbyPeer) {
        if (!Notifications.canPost(context)) return
        // Busy: requests still wait on the Available tab, but don't interrupt.
        if (settings.settings.first().status == UserStatus.BUSY) return
        val name = peer.recognizedAs?.let { contacts.get(it)?.username }
        val title = if (name != null) "$name wants to connect" else "A nearby phone wants to connect"
        val text = if (name != null) {
            "Looks like your contact. SidePing checks their identity after you accept."
        } else {
            "Device ${peer.deviceCode}. Only accept people you expect."
        }
        val code = peer.peerId.hashCode()
        val notification = NotificationCompat.Builder(context, Notifications.CHANNEL_REQUESTS)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setTimeoutAfter(PeerConnectionManager.ACCEPT_TIMEOUT_MS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(context, Notifications.CHANNEL_REQUESTS)
                    .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                    .setContentTitle("Connection request")
                    .build(),
            )
            .setContentIntent(Notifications.openAppIntent(context, requestCode = REQUEST_CODE_BASE + (code and 0xffff), available = true))
            .addAction(
                NotificationCompat.Action.Builder(0, "Accept", action(ConnectionRequestReceiver.ACTION_ACCEPT, peer.peerId, code))
                    .setAuthenticationRequired(true)
                    .build(),
            )
            .addAction(
                NotificationCompat.Action.Builder(0, "Decline", action(ConnectionRequestReceiver.ACTION_DECLINE, peer.peerId, code + 1))
                    .build(),
            )
            .build()
        try {
            NotificationManagerCompat.from(context).notify(tag(peer.peerId), Notifications.ID_REQUEST, notification)
        } catch (_: SecurityException) {
            // Notification permission revoked.
        }
    }

    private fun action(action: String, peerId: String, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, ConnectionRequestReceiver::class.java).setAction(action).putExtra(ConnectionRequestReceiver.EXTRA_PEER, peerId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun tag(peerId: String) = "request:$peerId"

    private companion object {
        const val REQUEST_CODE_BASE = 0x40000
    }
}
