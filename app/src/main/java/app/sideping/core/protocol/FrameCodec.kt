package app.sideping.core.protocol

import com.google.protobuf.InvalidProtocolBufferException
import app.sideping.core.protocol.proto.Frame

/**
 * Encodes/decodes wire frames. Enforces the size cap before handing bytes to the
 * protobuf parser and rejects unknown versions or empty bodies (docs/PROTOCOL.md §4).
 */
object FrameCodec {
    const val VERSION = 1

    /** Matches Nearby Connections' BYTES payload limit. */
    const val MAX_FRAME_BYTES = 32 * 1024

    sealed interface Result {
        data class Ok(val frame: Frame) : Result
        data class Invalid(val reason: String) : Result
    }

    fun encode(frame: Frame): ByteArray {
        val bytes = frame.toByteArray()
        require(bytes.size <= MAX_FRAME_BYTES) { "Frame too large: ${bytes.size}" }
        return bytes
    }

    fun decode(bytes: ByteArray): Result {
        if (bytes.isEmpty()) return Result.Invalid("empty frame")
        if (bytes.size > MAX_FRAME_BYTES) return Result.Invalid("frame too large")
        val frame = try {
            Frame.parseFrom(bytes)
        } catch (_: InvalidProtocolBufferException) {
            return Result.Invalid("malformed frame")
        }
        if (frame.version != VERSION) return Result.Invalid("unsupported version")
        if (frame.bodyCase == Frame.BodyCase.BODY_NOT_SET) return Result.Invalid("empty body")
        return Result.Ok(frame)
    }
}
