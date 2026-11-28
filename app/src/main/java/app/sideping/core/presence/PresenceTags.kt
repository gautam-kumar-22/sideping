package app.sideping.core.presence

import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Rotating presence tags (docs/PROTOCOL.md, presence). Each phone has a random 32-byte
 * presence secret that it gives only to authenticated contacts over the end-to-end
 * encrypted channel. While looking for phones it advertises
 *
 *     tag = HMAC-SHA256(secret, "SidePing/presence/v1" ‖ epoch)[:8],  epoch = time / 15 min
 *
 * Contacts holding the secret recognise the phone before connecting; anyone else sees an
 * unlinkable value that changes every epoch. Standard HMAC from the platform JCE; no
 * custom primitives.
 */
object PresenceTags {
    const val SECRET_BYTES = 32
    const val TAG_BYTES = 8
    const val EPOCH_MS = 15 * 60_000L
    private val LABEL = "SidePing/presence/v1".toByteArray(Charsets.US_ASCII)

    fun epochOf(millis: Long): Long = Math.floorDiv(millis, EPOCH_MS)

    fun nextEpochStart(millis: Long): Long = (epochOf(millis) + 1) * EPOCH_MS

    fun tag(secret: ByteArray, epoch: Long): ByteArray {
        require(secret.size == SECRET_BYTES) { "bad presence secret" }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret, "HmacSHA256"))
        mac.update(LABEL)
        mac.update(ByteBuffer.allocate(Long.SIZE_BYTES).putLong(epoch).array())
        return mac.doFinal().copyOf(TAG_BYTES)
    }

    /** Epochs accepted when matching, to tolerate clock differences between phones. */
    fun acceptedEpochs(nowMillis: Long): LongRange = epochOf(nowMillis).let { (it - 1)..(it + 1) }
}
