package app.sideping.core.power

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Tracks whether the battery is low and not charging. */
@Singleton
class BatteryMonitor @Inject constructor(@ApplicationContext private val context: Context) {
    private val _low = MutableStateFlow(false)
    val low: StateFlow<Boolean> = _low.asStateFlow()
    private var started = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = update(intent)
    }

    fun start() {
        if (started) return
        started = true
        // ACTION_BATTERY_CHANGED is sticky: registering returns the current state immediately.
        ContextCompat.registerReceiver(context, receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
            ?.let(::update)
    }

    private fun update(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        if (level < 0 || scale <= 0) return
        _low.value = isLow(level * 100 / scale, charging)
    }

    companion object {
        const val LOW_PERCENT = 15
        fun isLow(percent: Int, charging: Boolean) = !charging && percent <= LOW_PERCENT
    }
}
