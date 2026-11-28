package app.sideping.testing

import app.sideping.core.media.BlobStore
import app.sideping.core.media.ImageCodec

/**
 * JVM stand-in for the Android image codec: inputs starting with "IMG" are "images";
 * sanitising re-labels them "JPG" (proving the output is a new encoding) and enforces limits.
 */
class FakeImageCodec : ImageCodec {
    override fun sanitize(
        input: ByteArray,
        targetDimension: Int,
        maxBytes: Int,
        square: Boolean,
        maxSourceDimension: Int?,
        applyOrientation: Boolean,
    ): ByteArray? {
        val isImage = input.size >= 3 && (String(input, 0, 3) == "IMG" || String(input, 0, 3) == "JPG")
        if (!isImage) return null
        val out = "JPG".toByteArray() + input.copyOfRange(3, input.size)
        return out.takeIf { it.size <= maxBytes }
    }

    companion object {
        fun image(size: Int) = "IMG".toByteArray() + ByteArray(size - 3) { (it % 251).toByte() }
    }
}

class InMemoryBlobStore : BlobStore {
    val files = HashMap<String, ByteArray>()
    override fun put(key: String, bytes: ByteArray) { files[key] = bytes.copyOf() }
    override fun get(key: String) = files[key]?.copyOf()
    override fun delete(key: String) { files.remove(key) }
}
