package app.sideping.core.messaging

import com.google.protobuf.ByteString
import app.sideping.core.media.MediaLimits
import app.sideping.core.protocol.proto.AttachmentChunk
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class AttachmentAssemblerTest {
    private var now = 0L
    private val assembler = AttachmentAssembler { now }
    private val id = "00000000-0000-0000-0000-00000000000a"

    private fun data(size: Int) = Random(size).nextBytes(size)

    private fun feed(chunks: List<AttachmentChunk>, peer: String = "P"): List<AttachmentAssembler.Result> = chunks.map { assembler.add(peer, it) }

    @Test fun `reassembles in order`() {
        val d = data(100_000)
        val results = feed(AttachmentAssembler.split(id, d, 7))
        val done = results.last() as AttachmentAssembler.Result.Complete
        assertArrayEquals(d, done.data)
        assertEquals(7, done.sentAt)
        assertTrue(results.dropLast(1).all { it == AttachmentAssembler.Result.Incomplete })
    }

    @Test fun `reassembles out of order and ignores duplicate pieces`() {
        val d = data(80_000)
        val chunks = AttachmentAssembler.split(id, d, 1)
        val shuffled = (chunks + chunks.first()).shuffled(Random(3))
        val done = feed(shuffled).filterIsInstance<AttachmentAssembler.Result.Complete>().single()
        assertArrayEquals(d, done.data)
    }

    @Test fun `tampered piece fails the hash check`() {
        val chunks = AttachmentAssembler.split(id, data(50_000), 1).toMutableList()
        val bad = chunks[1].data.toByteArray().also { it[0] = (it[0].toInt() xor 1).toByte() }
        chunks[1] = chunks[1].toBuilder().setData(ByteString.copyFrom(bad)).build()
        assertEquals(AttachmentAssembler.Result.Rejected("hash mismatch"), feed(chunks).last())
    }

    @Test fun `inconsistent metadata between pieces is rejected`() {
        val chunks = AttachmentAssembler.split(id, data(50_000), 1)
        assembler.add("P", chunks[0])
        val other = chunks[1].toBuilder().setSentAt(999).build()
        assertEquals(AttachmentAssembler.Result.Rejected("inconsistent chunks"), assembler.add("P", other))
    }

    @Test fun `malformed pieces are rejected`() {
        val ok = AttachmentAssembler.split(id, data(30_000), 1).first()
        fun r(c: AttachmentChunk) = assembler.add("P", c)
        assertTrue(r(ok.toBuilder().setContentType("image/svg+xml").build()) is AttachmentAssembler.Result.Rejected)
        assertTrue(r(ok.toBuilder().setTotalSize(MediaLimits.PHOTO_MAX_BYTES + 1).build()) is AttachmentAssembler.Result.Rejected)
        assertTrue(r(ok.toBuilder().setCount(99).build()) is AttachmentAssembler.Result.Rejected)
        assertTrue(r(ok.toBuilder().setIndex(5).build()) is AttachmentAssembler.Result.Rejected)
        assertTrue(r(ok.toBuilder().setData(ByteString.copyFrom(ByteArray(10))).build()) is AttachmentAssembler.Result.Rejected)
        assertTrue(r(ok.toBuilder().setSha256(ByteString.copyFrom(ByteArray(3))).build()) is AttachmentAssembler.Result.Rejected)
    }

    @Test fun `at most two photos in progress per peer`() {
        fun first(n: Int) = AttachmentAssembler.split("00000000-0000-0000-0000-00000000000$n", data(50_000 + n), 1).first()
        assertEquals(AttachmentAssembler.Result.Incomplete, assembler.add("P", first(1)))
        assertEquals(AttachmentAssembler.Result.Incomplete, assembler.add("P", first(2)))
        assertTrue(assembler.add("P", first(3)) is AttachmentAssembler.Result.Rejected)
        assertEquals("another peer is unaffected", AttachmentAssembler.Result.Incomplete, assembler.add("Q", first(3)))
    }

    @Test fun `stale partial photos expire`() {
        val chunks = AttachmentAssembler.split(id, data(50_000), 1)
        assembler.add("P", chunks[0])
        now += AttachmentAssembler.TIMEOUT_MS + 1
        val rest = chunks.drop(1).map { assembler.add("P", it) }
        assertTrue("starting over: never completes", rest.none { it is AttachmentAssembler.Result.Complete })
    }

    @Test fun `disconnect drops partial photos`() {
        val chunks = AttachmentAssembler.split(id, data(50_000), 1)
        assembler.add("P", chunks[0])
        assembler.dropPeer("P")
        assertTrue(chunks.drop(1).map { assembler.add("P", it) }.none { it is AttachmentAssembler.Result.Complete })
    }
}
