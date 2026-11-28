package app.sideping.core.location

import android.util.Log
import com.google.protobuf.InvalidProtocolBufferException
import app.sideping.core.common.Clock
import app.sideping.core.common.IO_DISPATCHER
import app.sideping.core.contacts.ContactRepository
import app.sideping.core.networking.InboundMessage
import app.sideping.core.networking.PeerPolicy
import app.sideping.core.networking.SecureChannel
import app.sideping.core.protocol.proto.AppMessage
import app.sideping.core.protocol.proto.LocationShare
import app.sideping.core.relay.RelayRouter
import java.util.UUID
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Live location sharing with chosen contacts, for a limited time (docs/PROTOCOL.md, location).
 *
 * * Started and stopped only by the user; at most [MAX_DURATION_MS]; one share at a time.
 * * While SidePing is open, a fresh fix is sent every [UPDATE_INTERVAL_MS] to recipients that are
 *   directly connected; a contact who connects later gets the latest one. The first update and
 *   the stop message are also relayed so they reach contacts who aren't nearby.
 * * In the background no new fixes are taken (SidePing has no background location permission);
 *   contacts keep seeing the last one, marked with its age, until the share ends.
 * * Receivers accept shares only from contacts, validate every field, and store them sealed.
 */
/** [sender] started sharing with this phone until [until] (this phone's clock). */
data class StartedShare(val sender: String, val until: Long)

@Singleton
class LocationSharing @Inject constructor(
    private val channel: SecureChannel,
    private val relay: RelayRouter,
    private val store: LocationShareStore,
    private val contacts: ContactRepository,
    private val policy: PeerPolicy,
    private val location: LocationProvider,
    @Named(APP_VISIBLE) private val appVisible: Flow<Boolean>,
    private val clock: Clock,
    @Named(IO_DISPATCHER) dispatcher: CoroutineDispatcher,
) {
    sealed interface Result {
        data object Started : Result
        data object NoRecipients : Result
        data object BadDuration : Result
    }

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Mutex()
    private var started = false
    private var updates: Job? = null
    private var latest: LocationShare? = null

    private val _started = MutableSharedFlow<StartedShare>(extraBufferCapacity = 8)

    /** A contact began a new share with this phone (not each update). Used for notifications. */
    val sharesStarted: SharedFlow<StartedShare> = _started.asSharedFlow()

    /** A contact stopped sharing with this phone. */
    private val _stopped = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val sharesStopped: SharedFlow<String> = _stopped.asSharedFlow()

    val outgoing: Flow<OutgoingShare?> get() = store.observeOutgoing()
    val incoming: Flow<List<SharedLocation>> get() = store.observeIncoming()

    fun start() {
        if (started) return
        started = true
        scope.launch { channel.inbound.collect { handleSafely(it) } }
        scope.launch { relay.delivered.collect { handleSafely(it) } }
        scope.launch {
            var previous = emptySet<String>()
            channel.connectedPeers.collect { now ->
                val added = now - previous
                previous = now
                val share = store.outgoing() ?: return@collect
                val last = latest ?: return@collect
                added.filter { it in share.recipients }.forEach { channel.send(it, wrap(last)) }
            }
        }
        scope.launch {
            store.purgeExpired(clock.nowMillis())
            store.outgoing()?.let { resumeUpdates() }
        }
    }

    /** Begins sharing with [recipients] (contact fingerprints) for [durationMs]. User action only. */
    suspend fun startSharing(recipients: Collection<String>, durationMs: Long): Result {
        if (durationMs !in MIN_DURATION_MS..MAX_DURATION_MS) return Result.BadDuration
        val known = contacts.observeContacts().first().map { it.fingerprint }.toSet()
        val targets = recipients.filter { it in known && policy.allows(it) }.toSet()
        if (targets.isEmpty()) return Result.NoRecipients
        val now = clock.nowMillis()
        lock.withLock {
            store.outgoing()?.let { sendStop(it) }
            val share = OutgoingShare(UUID.randomUUID().toString(), targets, now, now + durationMs)
            store.setOutgoing(share)
            latest = null
        }
        resumeUpdates()
        return Result.Started
    }

    /** Ends the share for everyone it was sent to. */
    suspend fun stopSharing() {
        lock.withLock {
            val share = store.outgoing() ?: return
            sendStop(share)
            store.setOutgoing(null)
            latest = null
        }
        updates?.cancel()
        updates = null
    }

    private fun resumeUpdates() {
        updates?.cancel()
        updates = scope.launch {
            var first = true
            while (true) {
                val share = store.outgoing() ?: break
                if (clock.nowMillis() >= share.expiresAt) {
                    stopSharing()
                    break
                }
                appVisible.first { it } // No new fixes while SidePing is in the background.
                sendUpdate(share, first)
                first = false
                delay(UPDATE_INTERVAL_MS)
            }
        }
    }

    private suspend fun sendUpdate(share: OutgoingShare, relayToo: Boolean) {
        val fix = location.current(FIX_TIMEOUT_MS)
        val message = lock.withLock {
            if (store.outgoing()?.id != share.id) return
            LocationShare.newBuilder()
                .setShareId(share.id)
                .setSentAt(clock.nowMillis())
                .setExpiresAt(share.expiresAt)
                .apply {
                    val use = fix ?: latest?.takeIf { it.hasFix }?.toLocation()
                    if (use != null) setHasFix(true).setLatitude(use.latitude).setLongitude(use.longitude).setAccuracyM(use.accuracyMeters)
                }
                .build()
                .also { latest = it }
        }
        val payload = wrap(message)
        share.recipients.forEach { peer ->
            if (!channel.send(peer, payload) && relayToo) relay.originate(peer, payload, null)
        }
    }

    private suspend fun sendStop(share: OutgoingShare) {
        val stop = LocationShare.newBuilder()
            .setShareId(share.id)
            .setSentAt(clock.nowMillis())
            .setExpiresAt(share.expiresAt)
            .setStopped(true)
            .build()
        val payload = wrap(stop)
        share.recipients.forEach { peer -> if (!channel.send(peer, payload)) relay.originate(peer, payload, null) }
    }

    private suspend fun handleSafely(inbound: InboundMessage) {
        try {
            handle(inbound)
        } catch (e: Exception) {
            Log.w(TAG, "Location dropped: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun handle(inbound: InboundMessage) {
        val message = try {
            AppMessage.parseFrom(inbound.plaintext)
        } catch (_: InvalidProtocolBufferException) {
            return
        }
        if (!message.hasLocation()) return
        val sender = inbound.fingerprint
        if (!policy.allows(sender) || contacts.get(sender) == null) return
        val share = message.location
        if (!isValid(share)) return
        val existing = store.incoming(sender)
        if (share.stopped) {
            if (existing?.shareId == share.shareId) {
                store.removeIncoming(sender)
                _stopped.tryEmit(sender)
            }
            return
        }
        // Relayed copies can arrive late or out of order: keep the newest per share.
        if (existing != null && existing.shareId == share.shareId && existing.sentAt >= share.sentAt) return
        val now = clock.nowMillis()
        // The sender's clock may differ: measure the remaining time from its own timestamps.
        val remaining = (share.expiresAt - share.sentAt).coerceIn(0, MAX_DURATION_MS)
        if (remaining == 0L) return
        store.saveIncoming(sender, share, now, now + remaining)
        if (existing?.shareId != share.shareId) _started.tryEmit(StartedShare(sender, now + remaining))
    }

    private fun isValid(s: LocationShare): Boolean {
        if (s.shareId.length != 36 || runCatching { UUID.fromString(s.shareId) }.isFailure) return false
        if (s.expiresAt - s.sentAt > MAX_DURATION_MS + CLOCK_SLACK_MS) return false
        if (s.hasFix) {
            if (!s.latitude.isFinite() || s.latitude !in -90.0..90.0) return false
            if (!s.longitude.isFinite() || s.longitude !in -180.0..180.0) return false
            if (!s.accuracyM.isFinite() || s.accuracyM < 0f || s.accuracyM > 100_000f) return false
        }
        return true
    }

    private fun wrap(share: LocationShare) = AppMessage.newBuilder().setLocation(share).build().toByteArray()

    companion object {
        const val APP_VISIBLE = "app_visible"
        const val UPDATE_INTERVAL_MS = 2 * 60_000L
        const val MIN_DURATION_MS = 60_000L
        const val MAX_DURATION_MS = 8 * 60 * 60_000L
        val DURATIONS_MS = listOf(15 * 60_000L, 60 * 60_000L, MAX_DURATION_MS)
        private const val FIX_TIMEOUT_MS = 15_000L
        private const val CLOCK_SLACK_MS = 60_000L
        private const val TAG = "LocationSharing"
    }
}
