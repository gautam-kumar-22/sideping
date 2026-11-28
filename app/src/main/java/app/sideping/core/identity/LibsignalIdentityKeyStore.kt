package app.sideping.core.identity

import app.sideping.core.security.KeyWrapper
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.signal.libsignal.protocol.IdentityKeyPair
import java.io.File

/**
 * libsignal identity key pair, stored as a [KeyWrapper]-encrypted blob in [directory].
 * Key generation is done by libsignal; this class only persists and protects the result.
 */
class LibsignalIdentityKeyStore(
    private val directory: File,
    private val wrapper: KeyWrapper,
    private val io: CoroutineDispatcher,
) : IdentityKeyStore {

    private val mutex = Mutex()
    private val file get() = File(directory, FILE_NAME)

    override suspend fun publicKey(): ByteArray? = identityKeyPair()?.publicKey?.serialize()

    override suspend fun getOrCreate(): ByteArray = mutex.withLock {
        withContext(io) {
            (load() ?: generateAndStore()).publicKey.serialize()
        }
    }

    override suspend fun identityKeyPair(): IdentityKeyPair? = mutex.withLock { withContext(io) { load() } }

    override suspend fun delete() = mutex.withLock {
        withContext(io) {
            file.delete()
            wrapper.destroy()
        }
    }

    private fun load(): IdentityKeyPair? {
        if (!file.isFile) return null
        val plaintext = wrapper.unwrap(file.readBytes(), AAD)
        try {
            return IdentityKeyPair(plaintext)
        } finally {
            plaintext.fill(0)
        }
    }

    private fun generateAndStore(): IdentityKeyPair {
        val pair = IdentityKeyPair.generate()
        val plaintext = pair.serialize()
        val blob = try {
            wrapper.wrap(plaintext, AAD)
        } finally {
            plaintext.fill(0)
        }
        directory.mkdirs()
        // Write-then-rename so a crash never leaves a half-written key file.
        val tmp = File(directory, "$FILE_NAME.tmp")
        tmp.writeBytes(blob)
        check(tmp.renameTo(file)) { "Could not persist identity key" }
        return pair
    }

    private companion object {
        const val FILE_NAME = "identity_key_pair.bin"
        val AAD = "sideping/identity-key-pair/v1".toByteArray()
    }
}
