package app.sideping.core.profile

import android.util.Log
import com.google.protobuf.ByteString
import com.google.protobuf.InvalidProtocolBufferException
import app.sideping.core.common.IO_DISPATCHER
import app.sideping.core.identity.IdentityRepository
import app.sideping.core.media.ImageCodec
import app.sideping.core.media.MediaLimits
import app.sideping.core.networking.InboundMessage
import app.sideping.core.networking.PeerPolicy
import app.sideping.core.networking.SecureChannel
import app.sideping.core.protocol.proto.AppMessage
import app.sideping.core.protocol.proto.ProfilePhoto
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * Exchanges profile pictures with authenticated, directly connected peers only (never before
 * the identity check, never via relays). Incoming pictures are size-checked and re-encoded.
 */
@Singleton
class ProfileSync @Inject constructor(
    private val channel: SecureChannel,
    private val photos: ProfilePhotos,
    private val codec: ImageCodec,
    private val identity: IdentityRepository,
    private val policy: PeerPolicy,
    @Named(IO_DISPATCHER) dispatcher: CoroutineDispatcher,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var connected: Set<String> = emptySet()
    private var started = false

    fun start() {
        if (started) return
        started = true
        scope.launch {
            channel.connectedPeers.collect { now ->
                val added = now - connected
                connected = now
                if (added.isNotEmpty()) {
                    val payload = ownPayload()
                    added.forEach { channel.send(it, payload) }
                }
            }
        }
        scope.launch { channel.inbound.collect { onInboundSafely(it) } }
    }

    /** Sets (sanitising first) or removes this phone's picture and tells connected peers. */
    suspend fun setOwnPhoto(picked: ByteArray?): Boolean {
        val jpeg = picked?.let { codec.avatarFromPick(it) ?: return false }
        val me = myFingerprint()
        if (photos.store(me, jpeg, isSelf = true)) {
            val payload = ownPayload()
            connected.forEach { channel.send(it, payload) }
        }
        return true
    }

    private suspend fun ownPayload(): ByteArray {
        val jpeg = photos.load(myFingerprint()) ?: ByteArray(0)
        return AppMessage.newBuilder().setProfilePhoto(ProfilePhoto.newBuilder().setJpeg(ByteString.copyFrom(jpeg))).build().toByteArray()
    }

    private suspend fun onInboundSafely(inbound: InboundMessage) {
        try {
            onInbound(inbound)
        } catch (e: Exception) {
            Log.w(TAG, "Profile photo dropped: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun onInbound(inbound: InboundMessage) {
        val message = try {
            AppMessage.parseFrom(inbound.plaintext)
        } catch (_: InvalidProtocolBufferException) {
            return
        }
        if (!message.hasProfilePhoto()) return
        if (!policy.allows(inbound.fingerprint)) return
        val bytes = message.profilePhoto.jpeg
        val jpeg = when {
            bytes.isEmpty -> null
            bytes.size() > MediaLimits.AVATAR_MAX_BYTES -> return
            else -> codec.avatarFromPeer(bytes.toByteArray()) ?: return
        }
        photos.store(inbound.fingerprint, jpeg, isSelf = false)
    }

    private suspend fun myFingerprint() = identity.observeLocalIdentity().filterNotNull().first().fingerprint

    private companion object {
        const val TAG = "ProfileSync"
    }
}
