package app.sideping.testing

import app.sideping.core.location.LocationProvider
import app.sideping.core.location.LocationShareStore
import app.sideping.core.location.OutgoingShare
import app.sideping.core.location.SharedLocation
import app.sideping.core.protocol.proto.LocationShare
import app.sideping.core.sos.SosLocation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

class InMemoryLocationShareStore : LocationShareStore {
    val incoming = MutableStateFlow<Map<String, SharedLocation>>(emptyMap())
    val out = MutableStateFlow<OutgoingShare?>(null)

    override fun observeIncoming(): Flow<List<SharedLocation>> = incoming.map { it.values.toList() }
    override suspend fun incoming(sender: String) = incoming.value[sender]
    override suspend fun saveIncoming(sender: String, share: LocationShare, receivedAt: Long, expiresAt: Long) {
        val loc = if (share.hasFix) SosLocation(share.latitude, share.longitude, share.accuracyM) else null
        incoming.update { it + (sender to SharedLocation(sender, share.shareId, loc, share.sentAt, receivedAt, expiresAt)) }
    }
    override suspend fun removeIncoming(sender: String) = incoming.update { it - sender }
    override suspend fun purgeExpired(now: Long) = incoming.update { m -> m.filterValues { it.expiresAt > now } }
    override fun observeOutgoing(): Flow<OutgoingShare?> = out
    override suspend fun outgoing() = out.value
    override suspend fun setOutgoing(share: OutgoingShare?) { out.value = share }
}

class FakeLocationProvider(var fix: SosLocation? = SosLocation(51.5007, -0.1246, 10f)) : LocationProvider {
    var calls = 0
    override fun hasPermission() = true
    override suspend fun current(timeoutMs: Long): SosLocation? { calls++; return fix }
}
