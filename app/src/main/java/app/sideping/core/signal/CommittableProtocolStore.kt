package app.sideping.core.signal

import org.signal.libsignal.protocol.state.SignalProtocolStore

/** A libsignal store that can apply several writes atomically. */
interface CommittableProtocolStore : SignalProtocolStore {
    fun inTransaction(block: () -> Unit)
}
