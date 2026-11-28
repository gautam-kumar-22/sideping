package app.sideping.core.identity

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.sideping.core.security.KeystoreKeyWrapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** End-to-end on a device: libsignal Android natives + real Keystore KEK. */
@RunWith(AndroidJUnit4::class)
class LibsignalIdentityKeyStoreDeviceTest {
    private val dir = File(ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir, "identity-test")
    private val store = LibsignalIdentityKeyStore(dir, KeystoreKeyWrapper(), Dispatchers.IO)

    @After fun tearDown() = runTest { store.delete() }

    @Test fun createsPersistsAndDeletes() = runTest {
        store.delete()
        val pub = store.getOrCreate()
        assertArrayEquals(pub, LibsignalIdentityKeyStore(dir, KeystoreKeyWrapper(), Dispatchers.IO).publicKey())
        store.delete()
        assertNull(store.publicKey())
    }
}
