package app.sideping.core.networking

import android.util.Log
import com.google.protobuf.ByteString
import app.sideping.core.common.Clock
import app.sideping.core.contacts.ContactRepository
import app.sideping.core.presence.PresenceDirectory
import app.sideping.core.presence.PresenceTags
import app.sideping.core.protocol.FrameCodec
import app.sideping.core.protocol.HandshakeSession
import app.sideping.core.protocol.HandshakeStep
import app.sideping.core.protocol.proto.AppMessage
import app.sideping.core.protocol.proto.Envelope
import app.sideping.core.protocol.proto.Frame
import app.sideping.core.protocol.proto.Goodbye
import app.sideping.core.settings.SettingsRepository
import app.sideping.core.signal.LocalProtocolMaterial
import app.sideping.core.signal.ProtocolMaterialSource
import app.sideping.core.signal.StagedProtocolStore
import app.sideping.core.transport.ConnectionState
import app.sideping.core.transport.PeerTransport
import app.sideping.core.transport.TransportEvent
import app.sideping.core.transport.TransportException
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.SignalMessage

/** A nearby endpoint as the UI sees it. [username]/[fingerprint] are set only once authenticated. */
data class NearbyPeer(
    val peerId: String,
    val deviceCode: String,
    val state: ConnectionState,
    val incoming: Boolean = false,
    val username: String? = null,
    val fingerprint: String? = null,
    val failure: String? = null,
    /**
     * Contact this endpoint's presence tag belongs to, before (or without) authenticating.
     * Only a hint: the handshake must prove the same identity or the connection fails.
     */
    val recognizedAs: String? = null,
) {
    /** The contact this endpoint is (authenticated) or appears to be (presence tag). */
    val contactFingerprint: String? get() = fingerprint ?: recognizedAs
}

enum class PauseReason { LOW_BATTERY }

/** Lets higher layers veto an authenticated peer (e.g. a blocked contact). */
fun interface PeerPolicy {
    suspend fun allows(fingerprint: String): Boolean
}

data class NetworkState(
    /** The user asked to look for phones (may be paused or limited to the foreground). */
    val wantScanning: Boolean = false,
    /** Looking-for-phones mode is active right now. */
    val scanning: Boolean = false,
    /** Running while the app is closed, with duty-cycled discovery. */
    val background: Boolean = false,
    val paused: PauseReason? = null,
    val advertising: Boolean = false,
    /** Code other people see for this phone while it is advertising. */
    val localDeviceCode: String? = null,
    val peers: List<NearbyPeer> = emptyList(),
    val error: String? = null,
    /** Contacts with an automatic reconnection attempt scheduled. */
    val reconnecting: Set<String> = emptySet(),
    /** Contacts disconnected by hand (by either side): reconnect only by asking. */
    val manuallyDisconnected: Set<String> = emptySet(),
)

/**
 * Owns discovery, connection acceptance and the authentication handshake for every peer
 * (docs/PROTOCOL.md §3–4). All state changes run on one serial [dispatcher], so no locking
 * is needed; libsignal calls run there too, off the main thread.
 *
 * Discovery runs only while the user has asked for it *and* the app is in the foreground,
 * or in the background while [setKeepAlive] (ReachableService) is on.
 *
 * Contacts are recognised from their rotating presence tag ([PresenceDirectory]). With
 * auto-reconnect on, a recognised contact is connected to automatically (the phone with the
 * smaller fingerprint goes first) and its requests are accepted without asking; a lost
 * connection is retried with back-off. A user's own "Disconnect" is respected until they
 * connect again.
 */
@Singleton
class PeerConnectionManager @Inject constructor(
    private val transport: PeerTransport,
    private val keys: ProtocolMaterialSource,
    private val contacts: ContactRepository,
    private val settings: SettingsRepository,
    private val policy: PeerPolicy,
    private val clock: Clock,
    @Named(NETWORK_DISPATCHER) private val dispatcher: CoroutineDispatcher,
    private val presence: PresenceDirectory = PresenceDirectory.NONE,
) : SecureChannel, EndToEndCrypto {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val random = SecureRandom()

    private val _state = MutableStateFlow(NetworkState())
    val state: StateFlow<NetworkState> = _state.asStateFlow()

    private val peers = LinkedHashMap<String, NearbyPeer>()
    private val handshakes = HashMap<String, HandshakeSession>()
    private val timers = HashMap<String, Job>()
    private val badFrames = HashMap<String, Int>()
    private val frameWindows = HashMap<String, FrameWindow>()
    private val _inbound = MutableSharedFlow<InboundMessage>(extraBufferCapacity = 256)

    override val inbound: SharedFlow<InboundMessage> = _inbound.asSharedFlow()

    override val connectedPeers: Flow<Set<String>> = state
        .map { s -> s.peers.filter { it.state == ConnectionState.CONNECTED }.mapNotNull { it.fingerprint }.toSet() }
        .distinctUntilChanged()
    private var wantScanning = false
    private var inForeground = true
    private var keepAlive = false
    private var powerPaused = false
    private var discoveryOn = false
    private var dutyCycle: Job? = null
    private val failures = HashMap<String, MutableList<Long>>()
    private val incomingRequests = ArrayDeque<Long>()
    private var localEndpointInfo: ByteArray = byteArrayOf(ENDPOINT_INFO_V1) + ByteArray(2).also(random::nextBytes)
    private var rotation: Job? = null

    /**
     * Contacts where someone tapped Disconnect (either phone). Kept across restarts. They are
     * never reconnected or accepted automatically until a Connect is accepted again.
     */
    private val manualDisconnects = HashSet<String>()
    private val manualLoaded = CompletableDeferred<Unit>()
    private val reconnectAttempts = HashMap<String, Int>()
    private val reconnectJobs = HashMap<String, Job>()

    init {
        scope.launch {
            try {
                manualDisconnects += presence.pausedContacts()
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't load disconnected contacts: ${e.javaClass.simpleName}")
            }
            manualLoaded.complete(Unit)
            publish()
        }
        scope.launch { transport.observeEvents().collect { handle(it) } }
        scope.launch {
            settings.settings.map { it.discoverable }.distinctUntilChanged().drop(1).collect { visible ->
                applyRadio()
                // Back from Invisible: reconnect to contacts already in range.
                if (visible) {
                    peers.values.filter { it.state == ConnectionState.FOUND && it.contactFingerprint != null }
                        .forEach { considerAutoConnect(it.peerId, it.contactFingerprint!!, attempt = 0) }
                }
            }
        }
        scope.launch { presence.ownSecretChanges.drop(1).collect { if (_state.value.scanning) refreshEndpointInfo() } }
    }

    fun startScanning() = launch { wantScanning = true; applyRadio() }

    fun stopScanning() = launch { wantScanning = false; applyRadio() }

    /** "Refresh": forget current sightings and discover again (connections stay up). */
    fun refresh() = launch {
        if (!_state.value.scanning) {
            wantScanning = true
            applyRadio()
            return@launch
        }
        peers.values.filter { it.state == ConnectionState.FOUND }.forEach { peers.remove(it.peerId) }
        publish()
        try {
            if (discoveryOn) transport.stopDiscovery()
            transport.startDiscovery()
            discoveryOn = true
        } catch (e: TransportException) {
            Log.w(TAG, "Refresh failed: ${e.message}")
            _state.update { it.copy(error = e.message) }
        }
    }

    fun setForeground(foreground: Boolean) = launch { inForeground = foreground; applyRadio() }

    /** Keep looking for phones while the app is in the background (foreground service running). */
    fun setKeepAlive(enabled: Boolean) = launch { keepAlive = enabled; applyRadio() }

    /** Pause discovery/advertising (connections stay up), e.g. on low battery. */
    fun setPowerPaused(paused: Boolean) = launch { powerPaused = paused; applyRadio() }

    fun connect(peerId: String) = launch {
        val peer = peers[peerId] ?: return@launch
        if (peer.state !in CONNECTABLE) return@launch
        // Asking again is the user's choice; the other phone still has to accept.
        peer.contactFingerprint?.let { setManual(it, false); reconnectAttempts.remove(it) }
        if (activeCount() >= MAX_CONNECTIONS) return@launch fail(peerId, "Too many connections")
        put(peer.copy(state = ConnectionState.CONNECTING, incoming = false, failure = null))
        transportCall(peerId) { transport.requestConnection(peerId, localEndpointInfo) }
    }

    fun accept(peerId: String) = launch {
        val peer = peers[peerId] ?: return@launch
        if (peer.state != ConnectionState.AWAITING_ACCEPTANCE) return@launch
        if (activeCount() >= MAX_CONNECTIONS) {
            transportCall(peerId) { transport.rejectConnection(peerId) }
            return@launch fail(peerId, "Too many connections")
        }
        cancelTimer(peerId)
        peer.contactFingerprint?.let { setManual(it, false) }
        put(peer.copy(state = ConnectionState.CONNECTING))
        transportCall(peerId) { transport.acceptConnection(peerId) }
    }

    fun reject(peerId: String) = launch {
        if (peers[peerId]?.state != ConnectionState.AWAITING_ACCEPTANCE) return@launch
        cancelTimer(peerId)
        transportCall(peerId) { transport.rejectConnection(peerId) }
        remove(peerId)
    }

    /**
     * The user's Disconnect: tells the other phone (so neither reconnects automatically), then
     * closes the link. Either side reconnects only by tapping Connect and being accepted.
     */
    fun disconnect(peerId: String) = launch {
        val peer = peers[peerId] ?: return@launch
        peer.contactFingerprint?.let {
            setManual(it, true)
            cancelReconnect(it)
        }
        val fingerprint = peer.fingerprint
        if (peer.state == ConnectionState.CONNECTED && fingerprint != null) {
            val sent = send(fingerprint, GOODBYE)
            if (sent && transport.disconnectFlushMs > 0) delay(transport.disconnectFlushMs)
        }
        transport.disconnect(peerId)
        cleanup(peerId)
        peers[peerId]?.let { put(it.copy(state = ConnectionState.DISCONNECTED)) }
    }

    override suspend fun send(fingerprint: String, plaintext: ByteArray): Boolean = withContext(dispatcher) {
        val peer = peers.values.firstOrNull { it.state == ConnectionState.CONNECTED && it.fingerprint == fingerprint }
            ?: return@withContext false
        val material = keys.get()
        val ciphertext = try {
            sessionCipher(material, fingerprint).encrypt(plaintext)
        } catch (e: Exception) {
            Log.w(TAG, "Encrypt failed: ${e.javaClass.simpleName}")
            return@withContext false
        }
        val frame = Frame.newBuilder()
            .setVersion(FrameCodec.VERSION)
            .setEnvelope(Envelope.newBuilder().setCiphertextType(ciphertext.type).setCiphertext(ByteString.copyFrom(ciphertext.serialize())))
            .build()
        val bytes = try {
            FrameCodec.encode(frame)
        } catch (_: IllegalArgumentException) {
            return@withContext false
        }
        try {
            transport.send(peer.peerId, bytes)
            true
        } catch (e: TransportException) {
            Log.w(TAG, "Send failed: ${e.message}")
            false
        }
    }

    override suspend fun localRoutingId(): ByteArray = RoutingId.of(keys.get().fingerprint)

    override suspend fun encryptFor(fingerprint: String, plaintext: ByteArray): ByteArray? = withContext(dispatcher) {
        val material = keys.get()
        val address = SignalProtocolAddress(fingerprint, HandshakeSession.DEVICE_ID)
        if (!material.store.containsSession(address)) return@withContext null
        try {
            val message = sessionCipher(material, fingerprint).encrypt(plaintext)
            // Relayed packets must be decryptable without a live handshake.
            if (message.type == CiphertextMessage.WHISPER_TYPE) message.serialize() else null
        } catch (e: Exception) {
            Log.w(TAG, "Relay encrypt failed: ${e.javaClass.simpleName}")
            null
        }
    }

    override suspend fun decryptFromAny(ciphertext: ByteArray, candidates: Collection<String>): InboundMessage? =
        withContext(dispatcher) {
            val material = keys.get()
            val message = try {
                SignalMessage(ciphertext)
            } catch (_: Exception) {
                return@withContext null
            }
            for (fingerprint in candidates) {
                val address = SignalProtocolAddress(fingerprint, HandshakeSession.DEVICE_ID)
                if (!material.store.containsSession(address)) continue
                try {
                    // libsignal persists session changes only when decryption succeeds.
                    return@withContext InboundMessage(fingerprint, sessionCipher(material, fingerprint).decrypt(message))
                } catch (_: Exception) {
                    // Not from this contact (or a replay); try the next.
                }
            }
            null
        }

    private fun sessionCipher(material: LocalProtocolMaterial, peerFingerprint: String) =
        // libsignal argument order: SessionCipher(store, local, remote).
        SessionCipher(
            material.store,
            SignalProtocolAddress(material.fingerprint, HandshakeSession.DEVICE_ID),
            SignalProtocolAddress(peerFingerprint, HandshakeSession.DEVICE_ID),
        )

    private fun launch(block: suspend () -> Unit) = scope.launch { block() }

    // Radio

    private suspend fun applyRadio() {
        val active = wantScanning && (inForeground || keepAlive) && !powerPaused
        val inBackground = active && !inForeground
        val discoverable = settings.settings.first().discoverable
        try {
            if (active && !_state.value.scanning) {
                localEndpointInfo = buildEndpointInfo()
                _state.update { it.copy(scanning = true, error = null) }
                // Rotation matters only when advertising a presence tag (v2).
                if (localEndpointInfo[0] == ENDPOINT_INFO_V2) startRotation()
            }
            if (active && !inBackground) {
                stopDutyCycle()
                if (!discoveryOn) { transport.startDiscovery(); discoveryOn = true }
            }
            if (inBackground && dutyCycle == null) dutyCycle = scope.launch { runDutyCycle() }
            if (active && discoverable && !_state.value.advertising) {
                transport.startAdvertising(localEndpointInfo)
                _state.update { it.copy(advertising = true, localDeviceCode = deviceCode(localEndpointInfo)) }
            }
            if ((!active || !discoverable) && _state.value.advertising) {
                transport.stopAdvertising()
                _state.update { it.copy(advertising = false, localDeviceCode = null) }
            }
            if (!active) {
                stopDutyCycle()
                rotation?.cancel()
                rotation = null
                if (discoveryOn) { transport.stopDiscovery(); discoveryOn = false }
                if (_state.value.scanning) {
                    _state.update { it.copy(scanning = false) }
                    // Drop sightings; keep live connections.
                    peers.values.filter { it.state == ConnectionState.FOUND }.forEach { peers.remove(it.peerId) }
                    publish()
                }
            }
        } catch (e: TransportException) {
            Log.w(TAG, "Radio change failed: ${e.message}")
            stopDutyCycle()
            rotation?.cancel()
            rotation = null
            runCatching { transport.stopDiscovery(); transport.stopAdvertising() }
            discoveryOn = false
            wantScanning = false
            _state.update { it.copy(scanning = false, advertising = false, localDeviceCode = null, error = e.message) }
        }
        _state.update {
            it.copy(
                wantScanning = wantScanning,
                background = inBackground && it.scanning,
                paused = if (wantScanning && powerPaused) PauseReason.LOW_BATTERY else null,
            )
        }
    }

    /**
     * New device code and presence tag at every epoch boundary (and when our secret changes),
     * so people who aren't contacts can't follow this phone from one epoch to the next.
     */
    private fun startRotation() {
        rotation?.cancel()
        rotation = scope.launch {
            while (true) {
                val now = clock.nowMillis()
                delay((PresenceTags.nextEpochStart(now) - now).coerceAtLeast(1_000L) + random.nextInt(ROTATION_JITTER_MS))
                refreshEndpointInfo()
            }
        }
    }

    private suspend fun refreshEndpointInfo() {
        localEndpointInfo = buildEndpointInfo()
        if (!_state.value.advertising) return
        try {
            transport.stopAdvertising()
            transport.startAdvertising(localEndpointInfo)
            _state.update { it.copy(localDeviceCode = deviceCode(localEndpointInfo)) }
        } catch (e: TransportException) {
            Log.w(TAG, "Re-advertise failed: ${e.message}")
            _state.update { it.copy(advertising = false, localDeviceCode = null) }
        }
    }

    /** In the background, discover in short bursts to save battery; advertising stays on. */
    private suspend fun runDutyCycle() {
        while (true) {
            runCatching { if (!discoveryOn) { transport.startDiscovery(); discoveryOn = true } }
            delay(DUTY_ON_MS)
            runCatching { if (discoveryOn) { transport.stopDiscovery(); discoveryOn = false } }
            delay(DUTY_OFF_MS)
        }
    }

    private fun stopDutyCycle() {
        dutyCycle?.cancel()
        dutyCycle = null
    }

    // Transport events

    private suspend fun handle(event: TransportEvent) {
        when (event) {
            is TransportEvent.PeerFound -> {
                val info = parseEndpointInfo(event.endpointInfo) ?: return
                val existing = peers[event.peerId]
                if (existing == null || existing.state in CONNECTABLE) {
                    val recognized = recognize(info)
                    put(NearbyPeer(event.peerId, info.deviceCode, ConnectionState.FOUND, recognizedAs = recognized))
                    if (recognized != null) {
                        // Back in range: a fresh sighting earns a fresh set of attempts.
                        reconnectAttempts.remove(recognized)
                        considerAutoConnect(event.peerId, recognized, attempt = 0)
                    }
                }
            }
            is TransportEvent.PeerLost -> {
                val peer = peers[event.peerId]
                if (peer != null && peer.state in CONNECTABLE) {
                    peer.contactFingerprint?.let { presence.markSeen(it, clock.nowMillis()) }
                    remove(event.peerId)
                }
            }
            is TransportEvent.ConnectionRequested -> onConnectionRequested(event)
            is TransportEvent.Connected -> beginHandshake(event.peerId)
            is TransportEvent.PayloadReceived -> onPayload(event.peerId, event.payload)
            is TransportEvent.Disconnected -> {
                val peer = peers[event.peerId] ?: return
                // Already handled (we disconnected it ourselves); keep the failure reason.
                if (peer.state == ConnectionState.FAILED || peer.state == ConnectionState.DISCONNECTED) return
                val wasAuthenticating = peer.state == ConnectionState.AUTHENTICATING
                cleanup(event.peerId)
                put(
                    peer.copy(
                        state = if (wasAuthenticating) ConnectionState.FAILED else ConnectionState.DISCONNECTED,
                        failure = if (wasAuthenticating) "Disconnected during identity check" else null,
                    ),
                )
                val fingerprint = peer.fingerprint
                if (peer.state == ConnectionState.CONNECTED && fingerprint != null) {
                    presence.markSeen(fingerprint, clock.nowMillis())
                    val attempt = reconnectAttempts[fingerprint] ?: 0
                    reconnectAttempts[fingerprint] = attempt
                    considerAutoConnect(event.peerId, fingerprint, attempt)
                }
            }
            is TransportEvent.ConnectionFailed -> {
                cleanup(event.peerId)
                val declinedBy = peers[event.peerId]?.contactFingerprint
                if (peers.containsKey(event.peerId)) fail(event.peerId, "Connection failed")
                if (event.reason == REJECTED) {
                    // The other person declined: only ask again when this user taps Connect.
                    declinedBy?.let { setManual(it, true); cancelReconnect(it) }
                } else {
                    retryAutoConnect(event.peerId)
                }
            }
        }
    }

    private suspend fun onConnectionRequested(event: TransportEvent.ConnectionRequested) {
        val id = event.peerId
        val code = parseEndpointInfo(event.endpointInfo)
        if (code == null) {
            transportCall(id) { transport.rejectConnection(id) }
            return
        }
        if (!event.incoming) {
            // We asked for this connection; accept our side.
            val peer = peers[id] ?: NearbyPeer(id, code.deviceCode, ConnectionState.CONNECTING, recognizedAs = recognize(code))
            put(peer.copy(state = ConnectionState.CONNECTING))
            transportCall(id) { transport.acceptConnection(id) }
            return
        }
        val pending = peers.values.count { it.state == ConnectionState.AWAITING_ACCEPTANCE }
        if (activeCount() >= MAX_CONNECTIONS || pending >= MAX_PENDING_REQUESTS || backingOff(id) || !incomingRateOk()) {
            transportCall(id) { transport.rejectConnection(id) }
            return
        }
        val recognized = recognize(code)
        if (recognized != null && autoReconnectAllowed(recognized) && !connectedWith(recognized)) {
            // A contact we know, reconnecting: accept without asking (identity still checked).
            cancelReconnect(recognized)
            put(NearbyPeer(id, code.deviceCode, ConnectionState.CONNECTING, incoming = true, recognizedAs = recognized))
            transportCall(id) { transport.acceptConnection(id) }
            return
        }
        put(NearbyPeer(id, code.deviceCode, ConnectionState.AWAITING_ACCEPTANCE, incoming = true, recognizedAs = recognized))
        startTimer(id, ACCEPT_TIMEOUT_MS) {
            transportCall(id) { transport.rejectConnection(id) }
            remove(id)
        }
    }

    private suspend fun beginHandshake(peerId: String) {
        if (handshakes.containsKey(peerId)) return
        val peer = peers[peerId]
        if (peer == null || peer.state != ConnectionState.CONNECTING) {
            // Not a connection we accepted.
            transport.disconnect(peerId)
            return
        }
        val material = try {
            keys.get()
        } catch (e: Exception) {
            Log.e(TAG, "Local keys unavailable", e)
            transport.disconnect(peerId)
            return fail(peerId, "Couldn't load this phone's identity")
        }
        val session = HandshakeSession(material, StagedProtocolStore(material.store))
        handshakes[peerId] = session
        put(peer.copy(state = ConnectionState.AUTHENTICATING))
        startTimer(peerId, HANDSHAKE_TIMEOUT_MS) { abortHandshake(peerId, "Identity check timed out") }
        transportCall(peerId) { transport.send(peerId, session.start()) }
    }

    private suspend fun onPayload(peerId: String, payload: ByteArray) {
        if (!withinRate(peerId)) {
            Log.i(TAG, "Peer exceeded frame rate")
            transport.disconnect(peerId)
            cleanup(peerId)
            if (peers.containsKey(peerId)) fail(peerId, "Device sent too much data")
            return
        }
        val session = handshakes[peerId]
        if (session == null) {
            onApplicationFrame(peerId, payload)
            return
        }
        when (val step = session.onBytes(payload)) {
            HandshakeStep.Wait -> Unit
            is HandshakeStep.Send -> transportCall(peerId) { transport.send(peerId, step.frame) }
            is HandshakeStep.Fail -> {
                Log.i(TAG, "Handshake rejected: ${step.reason}")
                // The reason is a short protocol code or exception name, never key material.
                abortHandshake(peerId, "Identity check failed (${step.reason})")
            }
            is HandshakeStep.Complete -> {
                step.reply?.let { reply -> transportCall(peerId) { transport.send(peerId, reply) } }
                if (peers[peerId]?.state != ConnectionState.AUTHENTICATING) return
                val claimed = peers[peerId]?.recognizedAs
                if (claimed != null && claimed != step.peer.fingerprint) {
                    // Someone replayed a contact's presence tag. Commit nothing.
                    Log.i(TAG, "Presence tag did not match the authenticated identity")
                    return abortHandshake(peerId, "This device isn't the contact it appeared to be")
                }
                session.store.commit()
                handshakes.remove(peerId)
                cancelTimer(peerId)
                if (!policy.allows(step.peer.fingerprint)) {
                    transport.disconnect(peerId)
                    cleanup(peerId)
                    return fail(peerId, "Blocked contact")
                }
                val contact = contacts.recordAuthenticated(step.peer)
                val fingerprint = contact.fingerprint
                reconnectAttempts.remove(fingerprint)
                cancelReconnect(fingerprint)
                // Both people agreed to this connection, so automatic reconnection resumes.
                setManual(fingerprint, false)
                presence.markSeen(fingerprint, clock.nowMillis())
                // Drop stale entries (old endpoints) for the same person.
                peers.values
                    .filter { it.peerId != peerId && it.contactFingerprint == fingerprint && it.state in CONNECTABLE }
                    .forEach { peers.remove(it.peerId) }
                peers[peerId]?.let {
                    put(it.copy(state = ConnectionState.CONNECTED, username = contact.username, fingerprint = fingerprint))
                }
            }
        }
    }

    /** Envelope from an authenticated peer: decrypt and pass up. Anything else counts as bad. */
    private suspend fun onApplicationFrame(peerId: String, payload: ByteArray) {
        val peer = peers[peerId]
        val fingerprint = peer?.fingerprint
        if (peer?.state != ConnectionState.CONNECTED || fingerprint == null) {
            transport.disconnect(peerId)
            cleanup(peerId)
            if (peers.containsKey(peerId)) fail(peerId, "Unexpected data from device")
            return
        }
        val plaintext = (FrameCodec.decode(payload) as? FrameCodec.Result.Ok)?.frame
            ?.takeIf { it.hasEnvelope() && it.envelope.ciphertextType == CiphertextMessage.WHISPER_TYPE }
            ?.let { frame ->
                try {
                    sessionCipher(keys.get(), fingerprint).decrypt(SignalMessage(frame.envelope.ciphertext.toByteArray()))
                } catch (e: Exception) {
                    // Bad MAC, replayed counter, wrong session, etc.
                    Log.i(TAG, "Dropped envelope: ${e.javaClass.simpleName}")
                    null
                }
            }
        if (plaintext == null) {
            val count = (badFrames[peerId] ?: 0) + 1
            badFrames[peerId] = count
            if (count > MAX_BAD_FRAMES) {
                transport.disconnect(peerId)
                cleanup(peerId)
                fail(peerId, "Device sent invalid data")
            }
            return
        }
        if (isGoodbye(plaintext)) {
            // They tapped Disconnect: don't reconnect or accept automatically either.
            setManual(fingerprint, true)
            cancelReconnect(fingerprint)
            return
        }
        _inbound.emit(InboundMessage(fingerprint, plaintext))
    }

    private fun isGoodbye(plaintext: ByteArray): Boolean = try {
        AppMessage.parseFrom(plaintext).hasGoodbye()
    } catch (_: Exception) {
        false
    }

    private suspend fun setManual(fingerprint: String, on: Boolean) {
        val changed = if (on) manualDisconnects.add(fingerprint) else manualDisconnects.remove(fingerprint)
        if (!changed) return
        publish()
        try {
            presence.setPaused(fingerprint, on)
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't save disconnect state: ${e.javaClass.simpleName}")
        }
    }

    private class FrameWindow(var startedAt: Long, var count: Int)

    /** At most [MAX_FRAMES_PER_WINDOW] frames per [RATE_WINDOW_MS] from one peer. */
    private fun withinRate(peerId: String): Boolean {
        val now = System.nanoTime() / 1_000_000
        val window = frameWindows.getOrPut(peerId) { FrameWindow(now, 0) }
        if (now - window.startedAt > RATE_WINDOW_MS) {
            window.startedAt = now
            window.count = 0
        }
        return ++window.count <= MAX_FRAMES_PER_WINDOW
    }

    private suspend fun abortHandshake(peerId: String, reason: String) {
        failures.getOrPut(peerId) { mutableListOf() } += clock.nowMillis()
        transport.disconnect(peerId)
        cleanup(peerId)
        if (peers.containsKey(peerId)) fail(peerId, reason)
    }

    // Helpers

    private suspend fun transportCall(peerId: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: TransportException) {
            Log.w(TAG, "Transport call failed: ${e.message}")
            cleanup(peerId)
            if (peers.containsKey(peerId)) fail(peerId, "Connection failed")
            retryAutoConnect(peerId)
        }
    }

    // Auto-reconnect

    private suspend fun recognize(info: EndpointInfo): String? {
        val tag = info.presenceTag ?: return null
        val now = clock.nowMillis()
        val fingerprint = presence.identify(tag, now) ?: return null
        if (!policy.allows(fingerprint)) return null
        presence.markSeen(fingerprint, now)
        return fingerprint
    }

    private suspend fun autoReconnectAllowed(fingerprint: String): Boolean =
        manualLoaded.await().let { fingerprint !in manualDisconnects } && settings.settings.first().autoReconnect && policy.allows(fingerprint)

    private fun connectedWith(fingerprint: String) =
        peers.values.any { it.contactFingerprint == fingerprint && it.state in ACTIVE }

    /** After an automatic attempt failed, try again later (bounded). */
    private suspend fun retryAutoConnect(peerId: String) {
        val fingerprint = peers[peerId]?.contactFingerprint ?: return
        val attempt = reconnectAttempts[fingerprint] ?: return // Not in auto mode.
        considerAutoConnect(peerId, fingerprint, attempt)
    }

    /**
     * Schedules an automatic connection to [peerId]. To avoid both phones asking at once, the
     * one with the smaller fingerprint asks first; the other waits [AUTO_YIELD_MS] longer.
     */
    private suspend fun considerAutoConnect(peerId: String, fingerprint: String, attempt: Int) {
        if (attempt >= RECONNECT_DELAYS_MS.size) return
        // Invisible: don't reveal this phone by asking to connect. Tapping Connect still works.
        if (!settings.settings.first().discoverable) return
        if (!autoReconnectAllowed(fingerprint) || reconnectJobs[fingerprint]?.isActive == true) return
        val yieldMs = if (keys.get().fingerprint < fingerprint) 0L else AUTO_YIELD_MS
        val wait = (if (attempt == 0 && peers[peerId]?.state == ConnectionState.FOUND) 0L else RECONNECT_DELAYS_MS[attempt]) + yieldMs
        reconnectJobs[fingerprint] = scope.launch {
            delay(wait)
            reconnectJobs.remove(fingerprint)
            publish()
            val peer = peers[peerId] ?: return@launch
            if (peer.state !in CONNECTABLE || connectedWith(fingerprint) || !_state.value.scanning) return@launch
            if (!autoReconnectAllowed(fingerprint) || activeCount() >= MAX_CONNECTIONS || backingOff(peerId)) return@launch
            if (!settings.settings.first().discoverable) return@launch
            reconnectAttempts[fingerprint] = attempt + 1
            put(peer.copy(state = ConnectionState.CONNECTING, incoming = false, failure = null))
            transportCall(peerId) { transport.requestConnection(peerId, localEndpointInfo) }
        }
        publish()
    }

    private fun cancelReconnect(fingerprint: String) {
        reconnectJobs.remove(fingerprint)?.let {
            it.cancel()
            publish()
        }
    }

    private fun cleanup(peerId: String) {
        handshakes.remove(peerId)?.store?.discard()
        cancelTimer(peerId)
        badFrames.remove(peerId)
        frameWindows.remove(peerId)
    }

    private fun startTimer(peerId: String, millis: Long, onTimeout: suspend () -> Unit) {
        cancelTimer(peerId)
        timers[peerId] = scope.launch {
            delay(millis)
            timers.remove(peerId)
            onTimeout()
        }
    }

    private fun cancelTimer(peerId: String) {
        timers.remove(peerId)?.cancel()
    }

    /** Endpoints that failed the identity check repeatedly are refused for a while. */
    private fun backingOff(peerId: String): Boolean {
        val now = clock.nowMillis()
        val recent = failures[peerId]?.apply { removeAll { now - it > BACKOFF_WINDOW_MS } } ?: return false
        return recent.size >= BACKOFF_FAILURES
    }

    /** Caps how many connection requests this phone considers per minute. */
    private fun incomingRateOk(): Boolean {
        val now = clock.nowMillis()
        while (incomingRequests.isNotEmpty() && now - incomingRequests.first() > 60_000) incomingRequests.removeFirst()
        if (incomingRequests.size >= MAX_INCOMING_PER_MINUTE) return false
        incomingRequests.addLast(now)
        return true
    }

    private fun activeCount() = peers.values.count { it.state in ACTIVE }

    private fun fail(peerId: String, reason: String) {
        peers[peerId]?.let { put(it.copy(state = ConnectionState.FAILED, failure = reason)) }
    }

    private fun put(peer: NearbyPeer) {
        peers[peer.peerId] = peer
        publish()
    }

    private fun remove(peerId: String) {
        peers.remove(peerId)
        publish()
    }

    private fun publish() = _state.update { it.copy(peers = peers.values.toList(), reconnecting = reconnectJobs.keys.toSet(), manuallyDisconnected = manualDisconnects.toSet()) }

    /** `2 ‖ random(2) ‖ presence tag(8)`; version 1 (no tag) when presence is unavailable. */
    private suspend fun buildEndpointInfo(): ByteArray {
        val code = ByteArray(2).also(random::nextBytes)
        val tag = try {
            presence.ownTag(PresenceTags.epochOf(clock.nowMillis()))
        } catch (e: Exception) {
            Log.w(TAG, "No presence tag: ${e.javaClass.simpleName}")
            null
        }
        return if (tag == null) byteArrayOf(ENDPOINT_INFO_V1) + code else byteArrayOf(ENDPOINT_INFO_V2) + code + tag
    }

    class EndpointInfo(val deviceCode: String, val presenceTag: ByteArray?)

    companion object {
        const val NETWORK_DISPATCHER = "network"
        const val MAX_CONNECTIONS = 4
        const val MAX_PENDING_REQUESTS = 3
        const val MAX_BAD_FRAMES = 5
        const val MAX_FRAMES_PER_WINDOW = 120
        const val RATE_WINDOW_MS = 10_000L
        const val HANDSHAKE_TIMEOUT_MS = 20_000L
        const val ACCEPT_TIMEOUT_MS = 60_000L
        const val DUTY_ON_MS = 30_000L
        const val DUTY_OFF_MS = 90_000L
        const val BACKOFF_FAILURES = 3
        const val BACKOFF_WINDOW_MS = 10 * 60_000L
        const val MAX_INCOMING_PER_MINUTE = 10
        /** Waits before automatic attempt n (after a lost connection or a failed attempt). */
        val RECONNECT_DELAYS_MS = longArrayOf(2_000L, 5_000L, 15_000L, 30_000L, 60_000L)
        const val AUTO_YIELD_MS = 8_000L
        private const val ROTATION_JITTER_MS = 20_000
        private val GOODBYE = AppMessage.newBuilder().setGoodbye(Goodbye.getDefaultInstance()).build().toByteArray()
        private const val REJECTED = "STATUS_CONNECTION_REJECTED"
        private const val TAG = "PeerConnections"
        private const val ENDPOINT_INFO_V1: Byte = 1
        private const val ENDPOINT_INFO_V2: Byte = 2
        private val ACTIVE = setOf(ConnectionState.CONNECTING, ConnectionState.AUTHENTICATING, ConnectionState.CONNECTED)
        private val CONNECTABLE = setOf(ConnectionState.FOUND, ConnectionState.DISCONNECTED, ConnectionState.FAILED)

        /** Device code (and presence tag, v2), or null if this is not a SidePing endpoint. */
        fun parseEndpointInfo(info: ByteArray): EndpointInfo? = when {
            info.size == 3 && info[0] == ENDPOINT_INFO_V1 -> EndpointInfo(deviceCode(info), null)
            info.size == 3 + PresenceTags.TAG_BYTES && info[0] == ENDPOINT_INFO_V2 ->
                EndpointInfo(deviceCode(info), info.copyOfRange(3, info.size))
            else -> null
        }

        private fun deviceCode(info: ByteArray) = "%02X%02X".format(info[1], info[2])
    }
}
