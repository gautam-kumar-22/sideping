package app.sideping.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.sideping.core.settings.SettingsRepository
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Restarts "Stay reachable" after the phone restarts or SidePing is updated, but only if the
 * user left it on, onboarding is done and nearby permissions are still granted.
 */
@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {
    @Inject lateinit var settings: SettingsRepository

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val s = settings.settings.first()
                if (s.onboardingComplete && s.stayReachable && s.lookForPhones && ReachableService.permissionsGranted(context)) {
                    ReachableService.start(context)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
