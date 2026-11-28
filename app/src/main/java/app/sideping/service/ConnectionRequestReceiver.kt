package app.sideping.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.sideping.core.networking.PeerConnectionManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Accept / Decline buttons on a connection-request notification (not exported). */
@AndroidEntryPoint
class ConnectionRequestReceiver : BroadcastReceiver() {
    @Inject lateinit var manager: PeerConnectionManager
    @Inject lateinit var notifier: ConnectionRequestNotifier

    override fun onReceive(context: Context, intent: Intent) {
        val peerId = intent.getStringExtra(EXTRA_PEER)?.takeIf { it.length in 1..64 } ?: return
        when (intent.action) {
            ACTION_ACCEPT -> manager.accept(peerId)
            ACTION_DECLINE -> manager.reject(peerId)
            else -> return
        }
        notifier.cancel(peerId)
    }

    companion object {
        const val ACTION_ACCEPT = "app.sideping.action.ACCEPT_CONNECTION"
        const val ACTION_DECLINE = "app.sideping.action.DECLINE_CONNECTION"
        const val EXTRA_PEER = "app.sideping.extra.PEER"
    }
}
