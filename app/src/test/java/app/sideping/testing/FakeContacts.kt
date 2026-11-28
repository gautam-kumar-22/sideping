package app.sideping.testing

import app.sideping.core.contacts.Contact
import app.sideping.core.contacts.ContactRepository
import app.sideping.core.database.entity.TrustLevel
import app.sideping.core.protocol.AuthenticatedPeer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

class FakeContactRepository : ContactRepository {
    val contacts = MutableStateFlow<List<Contact>>(emptyList())
    override fun observeContacts(): Flow<List<Contact>> = contacts
    override suspend fun get(fingerprint: String) = contacts.value.firstOrNull { it.fingerprint == fingerprint }
    override suspend fun recordAuthenticated(peer: AuthenticatedPeer): Contact {
        val c = Contact(peer.fingerprint, peer.username, peer.identityKey, TrustLevel.UNVERIFIED, null, false)
        contacts.update { list -> list.filter { it.fingerprint != c.fingerprint } + c }
        return c
    }
    override suspend fun markVerified(fingerprint: String) =
        contacts.update { list -> list.map { if (it.fingerprint == fingerprint) it.copy(trust = TrustLevel.VERIFIED) else it } }
}
