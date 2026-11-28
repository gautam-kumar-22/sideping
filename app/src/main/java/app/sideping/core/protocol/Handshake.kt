package app.sideping.core.protocol

import com.google.protobuf.ByteString
import com.google.protobuf.InvalidProtocolBufferException
import app.sideping.core.identity.Fingerprint
import app.sideping.core.identity.Username
import app.sideping.core.protocol.proto.Auth
import app.sideping.core.protocol.proto.AuthPayload
import app.sideping.core.protocol.proto.Frame
import app.sideping.core.protocol.proto.Hello
import app.sideping.core.signal.LocalProtocolMaterial
import app.sideping.core.signal.StagedProtocolStore
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.SessionBuilder
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.kem.KEMPublicKey
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.PreKeySignalMessage
import org.signal.libsignal.protocol.message.SignalMessage
import org.signal.libsignal.protocol.state.PreKeyBundle
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom

/** A peer whose identity key was proven by the handshake. Not yet *verified* by the user. */
class AuthenticatedPeer(val identityKey: ByteArray, val username: String) {
    val fingerprint: String = Fingerprint.of(identityKey)
}

sealed interface HandshakeStep {
    data class Send(val frame: ByteArray) : HandshakeStep
    /** Done. [reply] must be sent before treating the peer as connected, if present. */
    class Complete(val peer: AuthenticatedPeer, val reply: ByteArray?) : HandshakeStep
    data object Wait : HandshakeStep
    data class Fail(val reason: String) : HandshakeStep
}

/**
 * One connection's authentication handshake (docs/PROTOCOL.md §4). Byte-in/byte-out and
 * single-threaded: the caller serializes calls and does the I/O. All crypto is libsignal;
 * this class only sequences messages and checks the transcript.
 *
 * On [HandshakeStep.Complete] the caller must call [StagedProtocolStore.commit] on [store];
 * on failure, [StagedProtocolStore.discard].
 */
class HandshakeSession(
    private val local: LocalProtocolMaterial,
    val store: StagedProtocolStore,
    random: SecureRandom = SecureRandom(),
) {
    private enum class State { AWAITING_HELLO, AWAITING_AUTH, AWAITING_AUTH_REPLY, DONE, FAILED }

    private val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
    private val localIdentity = local.identityKeyPair.publicKey.serialize()
    private val localAddress = SignalProtocolAddress(local.fingerprint, DEVICE_ID)
    private val ownHello: ByteArray = FrameCodec.encode(buildHello())

    private var state = State.AWAITING_HELLO
    private var framesReceived = 0
    private lateinit var peerIdentity: IdentityKey
    private lateinit var peerAddress: SignalProtocolAddress
    private lateinit var transcript: ByteArray
    private var peerUsername: String? = null

    /** The Hello frame to send as soon as the transport connects. */
    fun start(): ByteArray = ownHello

    fun onBytes(bytes: ByteArray): HandshakeStep {
        if (state == State.DONE || state == State.FAILED) return fail("handshake already finished")
        if (++framesReceived > MAX_FRAMES) return fail("too many frames")
        val frame = when (val decoded = FrameCodec.decode(bytes)) {
            is FrameCodec.Result.Invalid -> return fail(decoded.reason)
            is FrameCodec.Result.Ok -> decoded.frame
        }
        return try {
            when (state) {
                State.AWAITING_HELLO ->
                    if (frame.hasHello()) onHello(frame.hello, bytes) else fail("expected hello")
                State.AWAITING_AUTH ->
                    if (frame.hasAuth()) onInitiatorAuth(frame.auth) else fail("expected auth")
                State.AWAITING_AUTH_REPLY ->
                    if (frame.hasAuth()) onResponderAuth(frame.auth) else fail("expected auth reply")
                State.DONE, State.FAILED -> fail("handshake already finished")
            }
        } catch (e: Exception) {
            // libsignal signals bad signatures, keys and MACs with checked exceptions.
            fail("rejected: ${e.javaClass.simpleName}")
        }
    }

    private fun onHello(hello: Hello, rawHello: ByteArray): HandshakeStep {
        validateHello(hello)?.let { return fail(it) }
        val peerKeyBytes = hello.identityKey.toByteArray()
        val order = compareUnsigned(localIdentity, peerKeyBytes)
        if (order == 0) return fail("peer presented our own identity")
        peerIdentity = IdentityKey(peerKeyBytes)
        peerAddress = SignalProtocolAddress(Fingerprint.of(peerKeyBytes), DEVICE_ID)

        val initiator = order < 0
        transcript = if (initiator) transcriptHash(ownHello, rawHello) else transcriptHash(rawHello, ownHello)

        if (!initiator) {
            state = State.AWAITING_AUTH
            return HandshakeStep.Wait
        }
        val bundle = PreKeyBundle(
            hello.registrationId,
            DEVICE_ID,
            PreKeyBundle.NULL_PRE_KEY_ID,
            null,
            hello.signedPrekeyId,
            ECPublicKey(hello.signedPrekey.toByteArray()),
            hello.signedPrekeySignature.toByteArray(),
            peerIdentity,
            hello.kyberPrekeyId,
            KEMPublicKey(hello.kyberPrekey.toByteArray()),
            hello.kyberPrekeySignature.toByteArray(),
        )
        // Verifies both prekey signatures against the peer's identity key.
        // Note libsignal's argument order: SessionBuilder(store, remote, local).
        SessionBuilder(store, peerAddress, localAddress).process(bundle)
        val ciphertext = cipher().encrypt(authPayload())
        if (ciphertext.type != CiphertextMessage.PREKEY_TYPE) return fail("unexpected ciphertext type")
        state = State.AWAITING_AUTH_REPLY
        return HandshakeStep.Send(authFrame(ciphertext))
    }

    /** Responder side: initiator's PreKeySignalMessage. */
    private fun onInitiatorAuth(auth: Auth): HandshakeStep {
        if (auth.ciphertextType != CiphertextMessage.PREKEY_TYPE) return fail("expected prekey message")
        val message = PreKeySignalMessage(auth.ciphertext.toByteArray())
        if (message.identityKey != peerIdentity) return fail("identity mismatch")
        val payload = cipher().decrypt(message)
        checkPayload(payload)?.let { return fail(it) }

        val reply = cipher().encrypt(authPayload())
        if (reply.type != CiphertextMessage.WHISPER_TYPE) return fail("unexpected ciphertext type")
        state = State.DONE
        return HandshakeStep.Complete(AuthenticatedPeer(peerIdentity.serialize(), peerUsername!!), authFrame(reply))
    }

    /** Initiator side: responder's SignalMessage. */
    private fun onResponderAuth(auth: Auth): HandshakeStep {
        if (auth.ciphertextType != CiphertextMessage.WHISPER_TYPE) return fail("expected signal message")
        val payload = cipher().decrypt(SignalMessage(auth.ciphertext.toByteArray()))
        checkPayload(payload)?.let { return fail(it) }
        state = State.DONE
        return HandshakeStep.Complete(AuthenticatedPeer(peerIdentity.serialize(), peerUsername!!), null)
    }

    private fun checkPayload(plaintext: ByteArray): String? {
        val payload = try {
            AuthPayload.parseFrom(plaintext)
        } catch (_: InvalidProtocolBufferException) {
            return "malformed auth payload"
        }
        if (!MessageDigest.isEqual(payload.transcriptHash.toByteArray(), transcript)) return "transcript mismatch"
        val name = Username.validate(payload.username)
        if (name !is Username.Result.Valid || name.value != payload.username) return "invalid username"
        peerUsername = name.value
        return null
    }

    private fun validateHello(h: Hello): String? = when {
        h.nonce.size() != NONCE_BYTES -> "bad nonce"
        h.identityKey.size() != EC_KEY_BYTES -> "bad identity key"
        h.signedPrekey.size() != EC_KEY_BYTES -> "bad signed prekey"
        h.signedPrekeySignature.size() != SIGNATURE_BYTES -> "bad signed prekey signature"
        h.kyberPrekey.size() !in 1..MAX_KYBER_KEY_BYTES -> "bad kyber prekey"
        h.kyberPrekeySignature.size() != SIGNATURE_BYTES -> "bad kyber prekey signature"
        h.registrationId !in 1..MAX_REGISTRATION_ID -> "bad registration id"
        h.signedPrekeyId <= 0 || h.kyberPrekeyId <= 0 -> "bad prekey id"
        else -> null
    }

    private fun buildHello(): Frame {
        val signed = local.signedPreKey
        val kyber = local.kyberPreKey
        val hello = Hello.newBuilder()
            .setNonce(ByteString.copyFrom(nonce))
            .setRegistrationId(local.registrationId)
            .setIdentityKey(ByteString.copyFrom(localIdentity))
            .setSignedPrekeyId(signed.id)
            .setSignedPrekey(ByteString.copyFrom(signed.keyPair.publicKey.serialize()))
            .setSignedPrekeySignature(ByteString.copyFrom(signed.signature))
            .setKyberPrekeyId(kyber.id)
            .setKyberPrekey(ByteString.copyFrom(kyber.keyPair.publicKey.serialize()))
            .setKyberPrekeySignature(ByteString.copyFrom(kyber.signature))
            .build()
        return Frame.newBuilder().setVersion(FrameCodec.VERSION).setHello(hello).build()
    }

    private fun authPayload(): ByteArray = AuthPayload.newBuilder()
        .setTranscriptHash(ByteString.copyFrom(transcript))
        .setUsername(local.username)
        .build()
        .toByteArray()

    private fun authFrame(message: CiphertextMessage): ByteArray = FrameCodec.encode(
        Frame.newBuilder()
            .setVersion(FrameCodec.VERSION)
            .setAuth(Auth.newBuilder().setCiphertextType(message.type).setCiphertext(ByteString.copyFrom(message.serialize())))
            .build(),
    )

    // Note libsignal's argument order: SessionCipher(store, local, remote).
    private fun cipher() = SessionCipher(store, localAddress, peerAddress)

    private fun fail(reason: String): HandshakeStep {
        state = State.FAILED
        return HandshakeStep.Fail(reason)
    }

    companion object {
        const val DEVICE_ID = 1
        const val MAX_FRAMES = 4
        const val NONCE_BYTES = 32
        private const val EC_KEY_BYTES = 33
        private const val SIGNATURE_BYTES = 64
        private const val MAX_KYBER_KEY_BYTES = 2048
        private const val MAX_REGISTRATION_ID = 16380
        private val DOMAIN = "SidePing/handshake/v1".toByteArray()

        fun transcriptHash(initiatorHello: ByteArray, responderHello: ByteArray): ByteArray {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(DOMAIN)
            digest.update(ByteBuffer.allocate(4).putInt(initiatorHello.size).array())
            digest.update(initiatorHello)
            digest.update(ByteBuffer.allocate(4).putInt(responderHello.size).array())
            digest.update(responderHello)
            return digest.digest()
        }

        private fun compareUnsigned(a: ByteArray, b: ByteArray): Int {
            for (i in 0 until minOf(a.size, b.size)) {
                val c = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
                if (c != 0) return c
            }
            return a.size - b.size
        }
    }
}
