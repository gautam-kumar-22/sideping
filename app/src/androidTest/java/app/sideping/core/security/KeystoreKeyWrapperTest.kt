package app.sideping.core.security

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.SecretKey

/** Runs against the real Android Keystore; requires a device or emulator. */
@RunWith(AndroidJUnit4::class)
class KeystoreKeyWrapperTest {
    private val wrapper = KeystoreKeyWrapper()
    private val aad = "test".toByteArray()

    @After fun tearDown() = wrapper.destroy()

    @Test fun roundTrips() {
        val secret = ByteArray(64) { it.toByte() }
        assertArrayEquals(secret, wrapper.unwrap(wrapper.wrap(secret, aad), aad))
    }

    @Test fun rejectsTamperingAndWrongAssociatedData() {
        val blob = wrapper.wrap(byteArrayOf(1, 2, 3), aad)
        expectFailure { wrapper.unwrap(blob, "other".toByteArray()) }
        val tampered = blob.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        expectFailure { wrapper.unwrap(tampered, aad) }
        expectFailure { wrapper.unwrap(blob.copyOf(10), aad) }
    }

    @Test fun blobsAreUnreadableAfterDestroy() {
        val blob = wrapper.wrap(byteArrayOf(1), aad)
        wrapper.destroy()
        expectFailure { wrapper.unwrap(blob, aad) }
    }

    @Test fun kekIsNotExportable() {
        wrapper.wrap(byteArrayOf(1), aad)
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = ks.getKey("sideping_kek_v1", null) as SecretKey
        assertNull("Keystore key must not expose its encoding", key.encoded)
    }

    private fun expectFailure(block: () -> Unit) {
        try {
            block()
            fail("Expected GeneralSecurityException")
        } catch (_: GeneralSecurityException) {
        }
    }
}
