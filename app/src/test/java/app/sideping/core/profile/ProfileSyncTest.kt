package app.sideping.core.profile

import com.google.protobuf.ByteString
import app.sideping.core.identity.IdentityRepository
import app.sideping.core.identity.LocalIdentity
import app.sideping.core.media.EncryptedBlobStore
import app.sideping.core.media.MediaLimits
import app.sideping.core.networking.InboundMessage
import app.sideping.core.networking.PeerPolicy
import app.sideping.core.networking.SecureChannel
import app.sideping.core.protocol.proto.AppMessage
import app.sideping.core.protocol.proto.ProfilePhoto
import app.sideping.testing.FakeImageCodec
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileSyncTest {
    private val dispatcher = StandardTestDispatcher()
    private val me = "ME"

    private class FakePhotos : ProfilePhotos {
        val stored = MutableStateFlow<Map<String, ByteArray>>(emptyMap())
        override val hashes: Flow<Map<String, String>> = flowOf(emptyMap())
        override suspend fun load(fingerprint: String) = stored.value[fingerprint]
        override suspend fun store(fingerprint: String, jpeg: ByteArray?, isSelf: Boolean): Boolean {
            val old = stored.value[fingerprint]
            if (old?.let { EncryptedBlobStore.sha256Hex(it) } == jpeg?.let { EncryptedBlobStore.sha256Hex(it) }) return false
            stored.value = if (jpeg == null) stored.value - fingerprint else stored.value + (fingerprint to jpeg)
            return true
        }
    }

    private val photos = FakePhotos()
    private val blocked = mutableSetOf<String>()
    private val sent = mutableListOf<Pair<String, AppMessage>>()
    private val channel = object : SecureChannel {
        val connected = MutableStateFlow<Set<String>>(emptySet())
        val incoming = MutableSharedFlow<InboundMessage>(extraBufferCapacity = 16)
        override val connectedPeers = connected
        override val inbound = incoming
        override suspend fun send(fingerprint: String, plaintext: ByteArray): Boolean {
            sent += fingerprint to AppMessage.parseFrom(plaintext)
            return true
        }
    }
    private val identity = object : IdentityRepository {
        override fun observeLocalIdentity(): Flow<LocalIdentity?> = flowOf(LocalIdentity("u", "me", "me", me))
        override suspend fun createLocalIdentity(username: String) = error("unused")
    }
    private val sync = ProfileSync(channel, photos, FakeImageCodec(), identity, PeerPolicy { it !in blocked }, dispatcher)

    private fun TestScope.start() { sync.start(); runCurrent() }

    private fun TestScope.receive(from: String, jpeg: ByteArray) {
        channel.incoming.tryEmit(
            InboundMessage(from, AppMessage.newBuilder().setProfilePhoto(ProfilePhoto.newBuilder().setJpeg(ByteString.copyFrom(jpeg))).build().toByteArray()),
        )
        runCurrent()
    }

    @Test fun `own photo is sent to each newly authenticated peer`() = runTest(dispatcher) {
        start()
        assertTrue(sync.setOwnPhoto(FakeImageCodec.image(5_000)))
        channel.connected.value = setOf("A"); runCurrent()
        val (to, msg) = sent.single()
        assertEquals("A", to)
        assertEquals("JPG", String(msg.profilePhoto.jpeg.toByteArray(), 0, 3))
    }

    @Test fun `changing the photo updates connected peers and removing sends empty`() = runTest(dispatcher) {
        start()
        channel.connected.value = setOf("A"); runCurrent()
        sent.clear()
        sync.setOwnPhoto(FakeImageCodec.image(5_000)); runCurrent()
        assertFalse(sent.single().second.profilePhoto.jpeg.isEmpty)
        sync.setOwnPhoto(null); runCurrent()
        assertTrue(sent.last().second.profilePhoto.jpeg.isEmpty)
    }

    @Test fun `unusable pick is refused and nothing changes`() = runTest(dispatcher) {
        start()
        assertFalse(sync.setOwnPhoto("garbage".toByteArray()))
        assertNull(photos.stored.value[me])
    }

    @Test fun `received photo is sanitised and stored`() = runTest(dispatcher) {
        start()
        receive("A", FakeImageCodec.image(2_000))
        assertEquals("JPG", String(photos.stored.value["A"]!!, 0, 3))
    }

    @Test fun `oversized, invalid or blocked photos are ignored and empty removes`() = runTest(dispatcher) {
        start()
        receive("A", FakeImageCodec.image(MediaLimits.AVATAR_MAX_BYTES + 1))
        receive("A", "not an image".toByteArray())
        blocked += "B"
        receive("B", FakeImageCodec.image(1_000))
        assertTrue(photos.stored.value.isEmpty())

        receive("A", FakeImageCodec.image(1_000))
        receive("A", ByteArray(0))
        assertNull(photos.stored.value["A"])
    }
}
