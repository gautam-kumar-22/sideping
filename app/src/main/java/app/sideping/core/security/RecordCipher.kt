package app.sideping.core.security

import java.io.File
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypts secret database records (libsignal sessions and prekeys) at rest.
 * [associatedData] should name the table and row so blobs can't be moved between rows.
 */
interface RecordCipher {
    fun seal(plaintext: ByteArray, associatedData: ByteArray): ByteArray
    fun open(blob: ByteArray, associatedData: ByteArray): ByteArray
}

/**
 * Envelope encryption: a random 256-bit data key (DEK) encrypts records with AES-256-GCM
 * via the platform JCE; the DEK itself is stored wrapped by the Keystore [KeyWrapper].
 * Avoids a slow Keystore/StrongBox operation for every record.
 * Blob format: `version(1) ‖ iv(12) ‖ ciphertext‖tag(16)`.
 */
class EnvelopeRecordCipher(
    private val dekFile: File,
    private val wrapper: KeyWrapper,
    private val random: SecureRandom = SecureRandom(),
) : RecordCipher {

    private val dek: SecretKey by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { loadOrCreateDek() }

    override fun seal(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, dek, GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(associatedData)
        return byteArrayOf(VERSION) + iv + cipher.doFinal(plaintext)
    }

    override fun open(blob: ByteArray, associatedData: ByteArray): ByteArray {
        if (blob.size < 1 + IV_BYTES + TAG_BITS / 8 || blob[0] != VERSION) {
            throw GeneralSecurityException("Unsupported or truncated record")
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, dek, GCMParameterSpec(TAG_BITS, blob, 1, IV_BYTES))
        cipher.updateAAD(associatedData)
        return cipher.doFinal(blob, 1 + IV_BYTES, blob.size - 1 - IV_BYTES)
    }

    private fun loadOrCreateDek(): SecretKey {
        if (dekFile.isFile) {
            val raw = wrapper.unwrap(dekFile.readBytes(), DEK_AAD)
            return SecretKeySpec(raw, "AES").also { raw.fill(0) }
        }
        val raw = ByteArray(32).also(random::nextBytes)
        try {
            dekFile.parentFile?.mkdirs()
            val tmp = File(dekFile.parentFile, dekFile.name + ".tmp")
            tmp.writeBytes(wrapper.wrap(raw, DEK_AAD))
            check(tmp.renameTo(dekFile)) { "Could not persist data key" }
            return SecretKeySpec(raw, "AES")
        } finally {
            raw.fill(0)
        }
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val VERSION: Byte = 1
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        val DEK_AAD = "sideping/record-dek/v1".toByteArray()
    }
}
