package app.sideping.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.sideping.core.networking.NetworkState
import app.sideping.core.networking.PauseReason
import app.sideping.core.networking.PeerConnectionManager
import app.sideping.core.relay.RelayRouter
import app.sideping.core.relay.RelayUsageStats
import app.sideping.core.settings.SettingsRepository
import app.sideping.core.transport.ConnectionState
import app.sideping.feature.nearby.NearbyPermissions
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * "Stay reachable" (spec §10): a user-started foreground service that keeps discovery,
 * connections and relaying alive while the app is closed. Always shows a notification
 * with a Stop action. It cannot survive a force-stop, and some phones may still restrict it.
 */
@AndroidEntryPoint
class ReachableService : Service() {
    @Inject lateinit var manager: PeerConnectionManager
    @Inject lateinit var relay: RelayRouter
    @Inject lateinit var settings: SettingsRepository

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            scope.launch {
                settings.setStayReachable(false)
                stopSelf()
            }
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(
                this,
                Notifications.ID_REACHABLE,
                notification(NetworkState(), RelayUsageStats(0, 0)),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } catch (e: SecurityException) {
            // Nearby permissions were revoked: turn the setting off so we stop trying.
            Log.w(TAG, "Could not start foreground: ${e.javaClass.simpleName}")
            scope.launch { settings.setStayReachable(false) }
            stopSelf()
            return START_NOT_STICKY
        } catch (e: Exception) {
            // A background-start restriction; try again next time the app opens.
            Log.w(TAG, "Could not start foreground: ${e.javaClass.simpleName}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            manager.setKeepAlive(true)
            scope.launch {
                val s = settings.settings.first()
                if (!s.stayReachable || !s.lookForPhones) stopSelf() else manager.startScanning()
            }
            scope.launch {
                combine(manager.state, relay.usage) { s, u -> s to u }.collect { (s, u) -> updateNotification(s, u) }
            }
        }
        // If Android stops the service to free memory, it may restart it later.
        return START_STICKY
    }

    private var running = false

    override fun onDestroy() {
        manager.setKeepAlive(false)
        scope.cancel()
        super.onDestroy()
    }

    @SuppressLint("MissingPermission") // Checked by Notifications.canPost; revocation is caught.
    private fun updateNotification(state: NetworkState, usage: RelayUsageStats) {
        if (!Notifications.canPost(this)) return
        try {
            NotificationManagerCompat.from(this).notify(Notifications.ID_REACHABLE, notification(state, usage))
        } catch (_: SecurityException) {
            // Notification permission revoked; the service keeps running.
        }
    }

    private fun notification(state: NetworkState, usage: RelayUsageStats): Notification {
        val connected = state.peers.count { it.state == ConnectionState.CONNECTED }
        val text = buildList {
            add(
                when {
                    state.paused == PauseReason.LOW_BATTERY -> "Paused: battery low"
                    state.scanning -> "Looking for phones"
                    else -> "Not looking for phones"
                },
            )
            if (connected > 0) add("$connected connected")
            if (usage.packets > 0) add("carrying ${usage.packets} for others")
        }.joinToString(" · ")
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, ReachableService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, Notifications.CHANNEL_REACHABLE)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("SidePing is reachable")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(Notifications.openAppIntent(this))
            .addAction(0, "Stop", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val TAG = "ReachableService"
        private const val ACTION_STOP = "app.sideping.action.STOP_REACHABLE"

        /** Returns false if Android refused (e.g. started from the background). */
        fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, ReachableService::class.java))
            true
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException on Android 12+.
            Log.w(TAG, "Start refused: ${e.javaClass.simpleName}")
            false
        }

        fun permissionsGranted(context: Context): Boolean = NearbyPermissions.required().all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ReachableService::class.java))
        }
    }
}
