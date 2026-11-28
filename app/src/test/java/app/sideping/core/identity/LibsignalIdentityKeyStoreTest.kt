package app.sideping.core.identity

import app.sideping.testing.FakeKeyWrapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.signal.libsignal.protocol.IdentityKey
import java.io.File
import java.security.GeneralSecurityException

/** Runs libsignal's desktop native library on the JVM, with a fake KEK. */
class LibsignalIdentityKeyStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val wrapper = FakeKeyWrapper()
    private val dir by lazy { File(tmp.root, "identity") }
    private val store by lazy { LibsignalIdentityKeyStore(dir, wrapper, Dispatchers.Unconfined) }

    @Test fun `creates a libsignal identity once and reloads it`() = runTest {
        assertNull(store.publicKey())
        val pub = store.getOrCreate()

        assertEquals(33, pub.size) // type byte + Curve25519 point
        IdentityKey(pub) // parses as a libsignal identity key
        assertArrayEquals(pub, store.getOrCreate())
        assertArrayEquals(pub, store.publicKey())
        assertArrayEquals(pub, store.identityKeyPair()!!.publicKey.serialize())

        // A fresh instance over the same directory and KEK sees the same identity.
        val reopened = LibsignalIdentityKeyStore(dir, wrapper, Dispatchers.Unconfined)
        assertArrayEquals(pub, reopened.publicKey())
    }

    @Test fun `key file on disk contains no plaintext key material`() = runTest {
        store.getOrCreate()
        val serialized = store.identityKeyPair()!!.serialize()
        val onDisk = dir.listFiles()!!.single().readBytes()
        assertFalse(onDisk.containsSubsequence(serialized.copyOfRange(serialized.size - 32, serialized.size)))
        assertFalse(onDisk.containsSubsequence(store.publicKey()!!))
    }

    @Test fun `tampered key file is rejected`() = runTest {
        store.getOrCreate()
        val file = dir.listFiles()!!.single()
        val bytes = file.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 1).toByte()
        file.writeBytes(bytes)
        assertThrows<GeneralSecurityException> { store.identityKeyPair() }
    }

    @Test fun `delete removes the key file and destroys the KEK`() = runTest {
        store.getOrCreate()
        store.delete()
        assertNull(store.publicKey())
        assertTrue(wrapper.destroyed)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    private fun ByteArray.containsSubsequence(needle: ByteArray): Boolean =
        (0..size - needle.size).any { i -> needle.indices.all { this[i + it] == needle[it] } }

    private suspend inline fun <reified T : Throwable> assertThrows(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            assertTrue("Expected ${T::class.simpleName}, got $e", e is T)
            return
        }
        throw AssertionError("Expected ${T::class.simpleName}")
    }
}
