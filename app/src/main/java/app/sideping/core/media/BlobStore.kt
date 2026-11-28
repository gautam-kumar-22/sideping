package app.sideping.core.media

import app.sideping.core.security.RecordCipher
import java.io.File
import java.security.MessageDigest

/** Small encrypted files (photos) in app-private storage, keyed by a safe name. */
interface BlobStore {
    fun put(key: String, bytes: ByteArray)
    fun get(key: String): ByteArray?
    fun delete(key: String)
}

/** Each file is sealed with [RecordCipher] (AES-GCM under the Keystore-wrapped data key, AAD = key). */
class EncryptedBlobStore(
    private val root: File,
    private val cipher: RecordCipher,
) : BlobStore {

    override fun put(key: String, bytes: ByteArray) {
        val file = fileFor(key)
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(cipher.seal(bytes, aad(key)))
        check(tmp.renameTo(file)) { "Could not store blob" }
    }

    override fun get(key: String): ByteArray? {
        val file = fileFor(key)
        if (!file.isFile) return null
        return runCatching { cipher.open(file.readBytes(), aad(key)) }.getOrNull()
    }

    override fun delete(key: String) {
        fileFor(key).delete()
    }

    private fun fileFor(key: String): File {
        require(key.matches(SAFE_KEY)) { "Unsafe blob key" }
        return File(root, key)
    }

    private fun aad(key: String) = "blob|$key".toByteArray()

    companion object {
        private val SAFE_KEY = Regex("^[a-z]+/[A-Za-z0-9-]{1,80}$")

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
