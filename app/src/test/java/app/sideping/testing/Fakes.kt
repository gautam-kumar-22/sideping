package app.sideping.testing

import app.sideping.core.common.Clock
import app.sideping.core.identity.IdentityKeyStore
import app.sideping.core.security.KeyWrapper
import app.sideping.core.settings.SettingsRepository
import app.sideping.core.settings.UserSettings
import app.sideping.core.settings.UserStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.signal.libsignal.protocol.IdentityKeyPair
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.random.Random

/** In-memory stand-in for Android Keystore, which Robolectric cannot provide. Test-only. */
class FakeIdentityKeyStore(private val failOnCreate: Boolean = false) : IdentityKeyStore {
    var key: ByteArray? = null
    var createCalls = 0

    override suspend fun publicKey(): ByteArray? = key

    override suspend fun getOrCreate(): ByteArray {
        createCalls++
        if (failOnCreate) error("keystore unavailable")
        return key ?: Random.nextBytes(91).also { key = it }
    }

    override suspend fun identityKeyPair(): IdentityKeyPair? = null

    override suspend fun delete() {
        key = null
    }
}

/**
 * JVM stand-in for the Keystore-backed wrapper: same AES-GCM construction with an
 * in-memory key, so tampering and wrong associated data are still detected. Test-only.
 */
class FakeKeyWrapper : KeyWrapper {
    private var key: SecretKey? = null
    var destroyed = false

    private fun key(): SecretKey =
        key ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }

    override fun wrap(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(associatedData)
        return cipher.iv + cipher.doFinal(plaintext)
    }

    override fun unwrap(blob: ByteArray, associatedData: ByteArray): ByteArray {
        val k = key ?: throw GeneralSecurityException("KEK missing")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, blob, 0, 12))
        cipher.updateAAD(associatedData)
        return cipher.doFinal(blob, 12, blob.size - 12)
    }

    override fun destroy() {
        key = null
        destroyed = true
    }
}

class FakeClock(var now: Long = 1_700_000_000_000L) : Clock {
    override fun nowMillis(): Long = now
}

class FakeSettingsRepository : SettingsRepository {
    private val state = MutableStateFlow(UserSettings())
    override val settings: StateFlow<UserSettings> = state
    override suspend fun setOnboardingComplete(complete: Boolean) = state.update { it.copy(onboardingComplete = complete) }
    override suspend fun setDiscoverable(enabled: Boolean) = state.update {
        it.copy(
            discoverable = enabled,
            status = when {
                !enabled -> UserStatus.INVISIBLE
                it.status == UserStatus.INVISIBLE -> UserStatus.AVAILABLE
                else -> it.status
            },
        )
    }
    override suspend fun setStatus(status: UserStatus) = state.update { it.copy(status = status, discoverable = status != UserStatus.INVISIBLE) }
    override suspend fun setRelayEnabled(enabled: Boolean) = state.update { it.copy(relayEnabled = enabled) }
    override suspend fun setReadReceipts(enabled: Boolean) = state.update { it.copy(readReceipts = enabled) }
    override suspend fun setRelayPaused(paused: Boolean) = state.update { it.copy(relayPaused = paused) }
    override suspend fun setStayReachable(enabled: Boolean) = state.update { it.copy(stayReachable = enabled) }
    override suspend fun setPauseOnLowBattery(enabled: Boolean) = state.update { it.copy(pauseOnLowBattery = enabled) }
    override suspend fun setLookForPhones(enabled: Boolean) = state.update { it.copy(lookForPhones = enabled) }
    override suspend fun setAutoReconnect(enabled: Boolean) = state.update { it.copy(autoReconnect = enabled) }
}
