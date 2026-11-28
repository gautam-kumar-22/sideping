package app.sideping.core.status

import android.util.Log
import com.google.protobuf.InvalidProtocolBufferException
import app.sideping.core.common.IO_DISPATCHER
import app.sideping.core.networking.PeerPolicy
import app.sideping.core.networking.SecureChannel
import app.sideping.core.protocol.proto.AppMessage
import app.sideping.core.protocol.proto.PeerStatus
import app.sideping.core.settings.SettingsRepository
import app.sideping.core.settings.UserStatus
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What a connected contact told us about themselves. */
enum class ContactStatus { AVAILABLE, BUSY, INVISIBLE }

/**
 * Shares this phone's status (Available / Busy) with directly connected contacts only, end-to-end
 * encrypted and never relayed, and tracks theirs while connected. "Invisible" is sent too, so
 * connected contacts show this phone as offline (it also stops advertising and auto-connecting).
 */
@Singleton
class StatusSync @Inject constructor(
    private val channel: SecureChannel,
    private val settings: SettingsRepository,
    private val policy: PeerPolicy,
    @Named(IO_DISPATCHER) dispatcher: CoroutineDispatcher,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Mutex()
    private var connected: Set<String> = emptySet()
    private var started = false
    private val _statuses = MutableStateFlow<Map<String, ContactStatus>>(emptyMap())

    /** Status of each connected contact that has sent one. */
    val statuses: StateFlow<Map<String, ContactStatus>> = _statuses.asStateFlow()

    /** Connected contacts who chose to appear offline. */
    val invisible: Flow<Set<String>> = _statuses.map { all -> all.filterValues { it == ContactStatus.INVISIBLE }.keys }

    fun start() {
        if (started) return
        started = true
        scope.launch {
            channel.connectedPeers.collect { now ->
                val added = lock.withLock {
                    val gone = connected - now
                    if (gone.isNotEmpty()) _statuses.update { it - gone }
                    (now - connected).also { connected = now }
                }
                if (added.isNotEmpty()) {
                    val payload = payload(settings.settings.first().status)
                    added.filter { policy.allows(it) }.forEach { channel.send(it, payload) }
                }
            }
        }
        scope.launch {
            settings.settings.map { it.status.shared() }.distinctUntilChanged().drop(1).collect { kind ->
                val bytes = message(kind)
                lock.withLock { connected }.forEach { channel.send(it, bytes) }
            }
        }
        scope.launch {
            channel.inbound.collect { inbound ->
                try {
                    val message = try {
                        AppMessage.parseFrom(inbound.plaintext)
                    } catch (_: InvalidProtocolBufferException) {
                        return@collect
                    }
                    if (!message.hasStatus() || !policy.allows(inbound.fingerprint)) return@collect
                    val status = when (message.status.kind) {
                        PeerStatus.Kind.BUSY -> ContactStatus.BUSY
                        PeerStatus.Kind.AVAILABLE -> ContactStatus.AVAILABLE
                        PeerStatus.Kind.INVISIBLE -> ContactStatus.INVISIBLE
                        else -> return@collect
                    }
                    val stillConnected = lock.withLock { inbound.fingerprint in connected }
                    if (stillConnected) _statuses.update { it + (inbound.fingerprint to status) }
                } catch (e: Exception) {
                    Log.w(TAG, "Status dropped: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun UserStatus.shared() = when (this) {
        UserStatus.AVAILABLE -> PeerStatus.Kind.AVAILABLE
        UserStatus.BUSY -> PeerStatus.Kind.BUSY
        UserStatus.INVISIBLE -> PeerStatus.Kind.INVISIBLE
    }

    private fun payload(status: UserStatus) = message(status.shared())

    private fun message(kind: PeerStatus.Kind) =
        AppMessage.newBuilder().setStatus(PeerStatus.newBuilder().setKind(kind)).build().toByteArray()

    private companion object {
        const val TAG = "StatusSync"
    }
}
