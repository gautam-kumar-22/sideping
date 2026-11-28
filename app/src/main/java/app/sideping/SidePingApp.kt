package app.sideping

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.sideping.core.groups.GroupMessaging
import app.sideping.core.messaging.MessagingEngine
import app.sideping.core.networking.PeerConnectionManager
import app.sideping.core.power.BatteryMonitor
import app.sideping.core.presence.PresenceSync
import app.sideping.core.status.StatusSync
import app.sideping.core.location.LocationSharing
import app.sideping.core.profile.ProfileSync
import app.sideping.core.relay.RelayRouter
import app.sideping.core.settings.SettingsRepository
import app.sideping.core.sos.SosMessaging
import app.sideping.service.AppVisibility
import app.sideping.service.ConnectionRequestNotifier
import app.sideping.service.MessageNotifier
import app.sideping.service.Notifications
import app.sideping.service.ReachableService
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class SidePingApp : Application() {
    @Inject lateinit var connections: PeerConnectionManager
    @Inject lateinit var messaging: MessagingEngine
    @Inject lateinit var relay: RelayRouter
    @Inject lateinit var battery: BatteryMonitor
    @Inject lateinit var notifier: MessageNotifier
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var profileSync: ProfileSync
    @Inject lateinit var groups: GroupMessaging
    @Inject lateinit var sos: SosMessaging
    @Inject lateinit var presenceSync: PresenceSync
    @Inject lateinit var requestNotifier: ConnectionRequestNotifier
    @Inject lateinit var visibility: AppVisibility
    @Inject lateinit var statusSync: StatusSync
    @Inject lateinit var locationSharing: LocationSharing
    @Inject lateinit var locationNotifier: app.sideping.service.LocationShareNotifier

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
        battery.start()
        relay.start()
        messaging.start()
        notifier.start()
        profileSync.start()
        groups.start()
        sos.start()
        presenceSync.start()
        requestNotifier.start()
        statusSync.start()
        locationSharing.start()
        locationNotifier.start()

        // Discovery and advertising run while the app is visible, or in the background only
        // while the user-started ReachableService is running.
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                visibility.set(true)
                connections.setForeground(true)
            }

            override fun onStop(owner: LifecycleOwner) {
                visibility.set(false)
                connections.setForeground(false)
            }
        })

        appScope.launch {
            combine(battery.low, settings.settings.map { it.pauseOnLowBattery }) { low, enabled -> low && enabled }
                .distinctUntilChanged()
                .collect { paused ->
                    connections.setPowerPaused(paused)
                    relay.setPowerPaused(paused)
                }
        }

        // Look for phones whenever the app opens, unless the user tapped "Stop looking".
        // Permissions are asked for on the Available tab, never here.
        appScope.launch {
            combine(settings.settings, visibility.foreground) { s, visible ->
                visible && s.onboardingComplete && s.lookForPhones
            }
                .distinctUntilChanged()
                .collect { look -> if (look && ReachableService.permissionsGranted(this@SidePingApp)) connections.startScanning() }
        }

        appScope.launch {
            combine(settings.settings, visibility.foreground) { s, visible ->
                Triple(s.stayReachable && s.lookForPhones, s.onboardingComplete, visible)
            }
                .distinctUntilChanged()
                .collect { (on, onboarded, visible) ->
                    when {
                        !on -> ReachableService.stop(this@SidePingApp)
                        // Foreground services may only be started while the app is visible
                        // (or from BootReceiver after a restart).
                        onboarded && visible && ReachableService.permissionsGranted(this@SidePingApp) ->
                            ReachableService.start(this@SidePingApp)
                    }
                }
        }
    }
}
