package app.sideping.core.transport

import android.content.Context
import android.util.Log
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import com.google.android.gms.tasks.Task
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [PeerTransport] over Google Nearby Connections (P2P_CLUSTER). Requires Google Play
 * services. Nearby provides discovery and point-to-point links only; routing, trust and
 * authentication are SidePing's job (spec §5.1).
 */
@Singleton
class NearbyConnectionsTransport @Inject constructor(
    @ApplicationContext context: Context,
) : PeerTransport {

    private val client: ConnectionsClient = Nearby.getConnectionsClient(context)
    private val events = MutableSharedFlow<TransportEvent>(
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.SUSPEND,
    )

    override val maxPayloadBytes: Int = ConnectionsClient.MAX_BYTES_DATA_SIZE
    override val disconnectFlushMs: Long = 500L

    private fun emit(event: TransportEvent) {
        // Callbacks arrive on the main thread; never block it. A full buffer means the
        // consumer is far behind, so dropping is the safe choice.
        if (!events.tryEmit(event)) Log.w(TAG, "Event buffer full; dropped ${event.javaClass.simpleName}")
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            val bytes = payload.asBytes()
            if (payload.type != Payload.Type.BYTES || bytes == null) {
                // Files/streams are not part of the protocol yet; refuse them.
                client.cancelPayload(payload.id)
                return
            }
            emit(TransportEvent.PayloadReceived(endpointId, bytes))
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) = Unit
    }

    private val lifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            emit(TransportEvent.ConnectionRequested(endpointId, info.endpointInfo, info.isIncomingConnection))
        }

        override fun onConnectionResult(endpointId: String, resolution: ConnectionResolution) {
            val status = resolution.status
            emit(
                if (status.isSuccess) {
                    TransportEvent.Connected(endpointId)
                } else {
                    TransportEvent.ConnectionFailed(endpointId, ConnectionsStatusCodes.getStatusCodeString(status.statusCode))
                },
            )
        }

        override fun onDisconnected(endpointId: String) = emit(TransportEvent.Disconnected(endpointId))
    }

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            if (info.serviceId == SERVICE_ID) emit(TransportEvent.PeerFound(endpointId, info.endpointInfo))
        }

        override fun onEndpointLost(endpointId: String) = emit(TransportEvent.PeerLost(endpointId))
    }

    override suspend fun startAdvertising(endpointInfo: ByteArray) = call {
        client.startAdvertising(endpointInfo, SERVICE_ID, lifecycleCallback, AdvertisingOptions.Builder().setStrategy(STRATEGY).build())
    }

    override suspend fun stopAdvertising() = client.stopAdvertising()

    override suspend fun startDiscovery() = call {
        client.startDiscovery(SERVICE_ID, discoveryCallback, DiscoveryOptions.Builder().setStrategy(STRATEGY).build())
    }

    override suspend fun stopDiscovery() = client.stopDiscovery()

    override suspend fun requestConnection(peerId: String, localEndpointInfo: ByteArray) = call {
        client.requestConnection(localEndpointInfo, peerId, lifecycleCallback)
    }

    override suspend fun acceptConnection(peerId: String) = call { client.acceptConnection(peerId, payloadCallback) }

    override suspend fun rejectConnection(peerId: String) = call { client.rejectConnection(peerId) }

    override suspend fun disconnect(peerId: String) = client.disconnectFromEndpoint(peerId)

    override suspend fun send(peerId: String, payload: ByteArray) {
        if (payload.size > maxPayloadBytes) throw TransportException("Payload too large")
        call { client.sendPayload(peerId, Payload.fromBytes(payload)) }
    }

    override fun observeEvents(): Flow<TransportEvent> = events.asSharedFlow()

    private suspend fun call(block: () -> Task<Void>) {
        try {
            block().await()
        } catch (e: ApiException) {
            if (e.statusCode in IGNORABLE) return
            throw TransportException(ConnectionsStatusCodes.getStatusCodeString(e.statusCode), e)
        }
    }

    private companion object {
        const val TAG = "NearbyTransport"
        const val SERVICE_ID = "app.sideping.v1"
        val STRATEGY: Strategy = Strategy.P2P_CLUSTER
        val IGNORABLE = setOf(
            ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING,
            ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING,
            ConnectionsStatusCodes.STATUS_ALREADY_CONNECTED_TO_ENDPOINT,
        )
    }
}
