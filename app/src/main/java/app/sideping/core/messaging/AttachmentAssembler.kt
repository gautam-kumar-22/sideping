package app.sideping.core.messaging

import app.sideping.core.media.MediaLimits
import app.sideping.core.protocol.proto.AttachmentChunk
import java.security.MessageDigest

/**
 * Reassembles photo messages from [AttachmentChunk]s with strict limits (docs/PROTOCOL.md §8):
 * fixed chunk size, bounded total size, consistent metadata, at most [MAX_PENDING_PER_PEER]
 * partial photos per peer, and a SHA-256 check over the whole file. Not thread-safe.
 */
class AttachmentAssembler(private val nowMillis: () -> Long) {

    sealed interface Result {
        data object Incomplete : Result
        class Complete(val messageId: String, val data: ByteArray, val sentAt: Long) : Result
        data class Rejected(val reason: String) : Result
    }

    private class Partial(val first: AttachmentChunk, val startedAt: Long) {
        val parts = arrayOfNulls<ByteArray>(first.count)
        var received = 0
    }

    private val pending = HashMap<Pair<String, String>, Partial>()

    fun add(peer: String, chunk: AttachmentChunk): Result {
        expire()
        val error = validate(chunk)
        if (error != null) return Result.Rejected(error)
        val key = peer to chunk.messageId
        val partial = pending[key] ?: run {
            if (pending.keys.count { it.first == peer } >= MAX_PENDING_PER_PEER) return Result.Rejected("too many photos in progress")
            Partial(chunk, nowMillis()).also { pending[key] = it }
        }
        val first = partial.first
        if (chunk.count != first.count || chunk.totalSize != first.totalSize || chunk.sha256 != first.sha256 ||
            chunk.contentType != first.contentType || chunk.sentAt != first.sentAt
        ) {
            pending.remove(key)
            return Result.Rejected("inconsistent chunks")
        }
        if (partial.parts[chunk.index] == null) {
            partial.parts[chunk.index] = chunk.data.toByteArray()
            partial.received++
        }
        if (partial.received < first.count) return Result.Incomplete

        pending.remove(key)
        val data = ByteArray(first.totalSize)
        var offset = 0
        partial.parts.forEach { part -> part!!.copyInto(data, offset); offset += part.size }
        val hash = MessageDigest.getInstance("SHA-256").digest(data)
        if (!MessageDigest.isEqual(hash, first.sha256.toByteArray())) return Result.Rejected("hash mismatch")
        return Result.Complete(first.messageId, data, first.sentAt)
    }

    fun dropPeer(peer: String) {
        pending.keys.removeAll { it.first == peer }
    }

    private fun expire() {
        val now = nowMillis()
        pending.entries.removeAll { now - it.value.startedAt > TIMEOUT_MS }
    }

    private fun validate(c: AttachmentChunk): String? {
        if (c.contentType != CONTENT_TYPE) return "unsupported type"
        if (c.totalSize !in 1..MediaLimits.PHOTO_MAX_BYTES) return "bad size"
        val expectedCount = (c.totalSize + CHUNK_BYTES - 1) / CHUNK_BYTES
        if (c.count != expectedCount) return "bad chunk count"
        if (c.index !in 0 until c.count) return "bad index"
        val expectedSize = if (c.index == c.count - 1) c.totalSize - CHUNK_BYTES * (c.count - 1) else CHUNK_BYTES
        if (c.data.size() != expectedSize) return "bad chunk size"
        if (c.sha256.size() != 32) return "bad hash"
        return null
    }

    companion object {
        const val CHUNK_BYTES = 24 * 1024
        const val CONTENT_TYPE = "image/jpeg"
        const val MAX_PENDING_PER_PEER = 2
        const val TIMEOUT_MS = 2 * 60_000L

        /** Splits [data] into chunks the assembler accepts. */
        fun split(messageId: String, data: ByteArray, sentAt: Long): List<AttachmentChunk> {
            val hash = com.google.protobuf.ByteString.copyFrom(MessageDigest.getInstance("SHA-256").digest(data))
            val count = (data.size + CHUNK_BYTES - 1) / CHUNK_BYTES
            return (0 until count).map { i ->
                val from = i * CHUNK_BYTES
                AttachmentChunk.newBuilder()
                    .setMessageId(messageId)
                    .setIndex(i)
                    .setCount(count)
                    .setTotalSize(data.size)
                    .setContentType(CONTENT_TYPE)
                    .setSha256(hash)
                    .setSentAt(sentAt)
                    .setData(com.google.protobuf.ByteString.copyFrom(data, from, minOf(CHUNK_BYTES, data.size - from)))
                    .build()
            }
        }
    }
}
