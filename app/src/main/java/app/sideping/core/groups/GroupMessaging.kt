package app.sideping.core.groups

import android.util.Log
import com.google.protobuf.InvalidProtocolBufferException
import app.sideping.core.common.Clock
import app.sideping.core.common.IO_DISPATCHER
import app.sideping.core.contacts.ContactRepository
import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.identity.IdentityRepository
import app.sideping.core.identity.LocalIdentity
import app.sideping.core.identity.Username
import app.sideping.core.messaging.MessagingEngine
import app.sideping.core.networking.InboundMessage
import app.sideping.core.networking.PeerPolicy
import app.sideping.core.networking.SecureChannel
import app.sideping.core.protocol.proto.AppMessage
import app.sideping.core.protocol.proto.GroupLeave
import app.sideping.core.protocol.proto.GroupMessage
import app.sideping.core.protocol.proto.GroupText
import app.sideping.core.protocol.proto.GroupUpdate
import app.sideping.core.protocol.proto.Receipt
import app.sideping.core.relay.RelayRouter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/** A new incoming group message (for notifications). */
class GroupNotice(val groupId: String, val groupName: String, val senderName: String, val body: String)

/**
 * Group messaging by pairwise fan-out (docs/PROTOCOL.md §7 "Groups"). Every message is
 * encrypted separately for each member in the existing 1:1 libsignal session, so no new
 * cryptography is involved. Consequences:
 *  - a member can only receive from members it has met (has a session with); copies for
 *    members not met yet wait and are sent once they meet;
 *  - membership is decided by the group's creator (admin) only; updates are accepted only
 *    when they arrive in the admin's own authenticated session and carry a higher version.
 */
@Singleton
class GroupMessaging @Inject constructor(
    private val channel: SecureChannel,
    private val relay: RelayRouter,
    private val store: GroupStore,
    private val contacts: ContactRepository,
    private val identity: IdentityRepository,
    private val policy: PeerPolicy,
    private val clock: Clock,
    @Named(IO_DISPATCHER) dispatcher: CoroutineDispatcher,
) {
    sealed interface Result {
        data class Ok(val id: String) : Result
        data object Empty : Result
        data object TooLong : Result
        data object InvalidName : Result
        data object InvalidMembers : Result
        data object TooManyMembers : Result
        data object NotAdmin : Result
        data object NotMember : Result
    }

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val sendLock = Mutex()
    private var started = false
    private val _notices = MutableSharedFlow<GroupNotice>(extraBufferCapacity = 32)
    val notices: SharedFlow<GroupNotice> = _notices.asSharedFlow()

    fun start() {
        if (started) return
        started = true
        scope.launch { channel.inbound.collect { handleSafely(it) } }
        scope.launch { relay.delivered.collect { handleSafely(it) } }
        scope.launch {
            relay.relayedMessageIds.collect { tag ->
                parseRelayTag(tag)?.let { (id, peer) -> store.setRecipientState(id, peer, DeliveryState.RELAYED) }
            }
        }
        scope.launch {
            var previous = emptySet<String>()
            channel.connectedPeers.collect { now ->
                (now - previous).forEach { peer -> scope.launch { onPeerConnected(peer) } }
                previous = now
            }
        }
        scope.launch { store.expireUnconfirmed(clock.nowMillis() - MessagingEngine.RETRY_WINDOW_MS) }
    }

    // Admin actions

    suspend fun createGroup(name: String, memberFingerprints: Collection<String>): Result {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_NAME_CHARS) return Result.InvalidName
        val others = memberFingerprints.toSet()
        if (others.isEmpty()) return Result.InvalidMembers
        if (others.size + 1 > MAX_MEMBERS) return Result.TooManyMembers
        val me = me()
        val known = contacts.observeContacts().first().associateBy { it.fingerprint }
        if (others.any { it == me.fingerprint || it !in known }) return Result.InvalidMembers
        val group = Group(
            id = UUID.randomUUID().toString(),
            name = trimmed,
            adminId = me.fingerprint,
            version = 1,
            members = listOf(GroupMember(me.fingerprint, me.username)) + others.map { GroupMember(it, known.getValue(it).username) },
        )
        store.applyUpdate(group, clock.nowMillis())
        distribute(group, others)
        return Result.Ok(group.id)
    }

    suspend fun addMembers(groupId: String, fingerprints: Collection<String>): Result = editAsAdmin(groupId) { group, me ->
        val known = contacts.observeContacts().first().associateBy { it.fingerprint }
        val added = fingerprints.filter { !group.isMember(it) }
        if (added.any { it !in known || it == me }) return@editAsAdmin null
        group.copy(members = group.members + added.map { GroupMember(it, known.getValue(it).username) })
    }

    suspend fun removeMembers(groupId: String, fingerprints: Collection<String>): Result = editAsAdmin(groupId) { group, me ->
        if (me in fingerprints) return@editAsAdmin null
        group.copy(members = group.members.filter { it.fingerprint !in fingerprints })
    }

    suspend fun rename(groupId: String, name: String): Result {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_NAME_CHARS) return Result.InvalidName
        return editAsAdmin(groupId) { group, _ -> group.copy(name = trimmed) }
    }

    private suspend fun editAsAdmin(groupId: String, change: suspend (Group, String) -> Group?): Result {
        val me = me().fingerprint
        val group = store.get(groupId) ?: return Result.NotMember
        if (group.adminId != me || group.left) return Result.NotAdmin
        val next = change(group, me)?.copy(version = group.version + 1) ?: return Result.InvalidMembers
        if (next.members.size > MAX_MEMBERS) return Result.TooManyMembers
        if (next.members.size < 2) return Result.InvalidMembers
        store.applyUpdate(next, clock.nowMillis())
        // Removed members get the update too, so they know they're out.
        distribute(next, (group.members + next.members).map { it.fingerprint }.toSet() - me)
        return Result.Ok(groupId)
    }

    /** Leaves a group (members only; the admin can't leave in this version). */
    suspend fun leave(groupId: String): Result {
        val me = me().fingerprint
        val group = store.get(groupId) ?: return Result.NotMember
        if (group.adminId == me) return Result.NotAdmin
        if (!group.left) deliver(group.adminId, wrap(groupId) { setLeave(GroupLeave.getDefaultInstance()) }, tag = null)
        store.markLeft(groupId, clock.nowMillis())
        return Result.Ok(groupId)
    }

    // Messages

    suspend fun sendText(groupId: String, text: String): Result {
        if (text.isBlank()) return Result.Empty
        if (text.length > MessagingEngine.MAX_TEXT_CHARS) return Result.TooLong
        val me = me().fingerprint
        val group = store.get(groupId) ?: return Result.NotMember
        if (group.left || !group.isMember(me)) return Result.NotMember
        val id = UUID.randomUUID().toString()
        val now = clock.nowMillis()
        val recipients = group.members.map { it.fingerprint } - me
        store.insertOutgoingText(id, groupId, me, text, now, recipients)
        val payload = textPayload(groupId, id, text, now)
        sendLock.withLock {
            recipients.forEach { peer ->
                if (channel.send(peer, payload)) {
                    store.setRecipientState(id, peer, DeliveryState.SENT_TO_PEER)
                } else {
                    // Not connected: via relays if we've met them; otherwise it waits.
                    relay.originate(peer, payload, relayTag(id, peer))
                }
            }
        }
        return Result.Ok(id)
    }

    private suspend fun onPeerConnected(peer: String) {
        val me = me().fingerprint
        sendLock.withLock {
            store.expireUnconfirmed(clock.nowMillis() - MessagingEngine.RETRY_WINDOW_MS)
            // Admin: make sure every member has the latest group state.
            store.observeGroups().first().filter { it.adminId == me && !it.left && it.isMember(peer) }.forEach {
                channel.send(peer, updatePayload(it))
            }
            for (pending in store.pendingFor(peer)) {
                val m = pending.message
                if (!channel.send(peer, textPayload(pending.groupId, m.id, m.body, m.createdAt))) break
                store.setRecipientState(m.id, peer, DeliveryState.SENT_TO_PEER)
            }
        }
    }

    // Inbound

    private suspend fun handleSafely(inbound: InboundMessage) {
        try {
            handle(inbound)
        } catch (e: Exception) {
            Log.w(TAG, "Group message dropped: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun handle(inbound: InboundMessage) {
        val message = try {
            AppMessage.parseFrom(inbound.plaintext)
        } catch (_: InvalidProtocolBufferException) {
            return
        }
        val sender = inbound.fingerprint
        if (message.hasReceipt()) {
            onReceipt(sender, message.receipt)
            return
        }
        if (!message.hasGroup() || !policy.allows(sender)) return
        val g = message.group
        if (!isUuid(g.groupId)) return
        when (g.bodyCase) {
            GroupMessage.BodyCase.UPDATE -> onUpdate(sender, g.groupId, g.update)
            GroupMessage.BodyCase.TEXT -> onText(sender, g.groupId, g.text)
            GroupMessage.BodyCase.LEAVE -> onLeave(sender, g.groupId)
            else -> Unit
        }
    }

    private suspend fun onUpdate(sender: String, groupId: String, u: GroupUpdate) {
        if (u.admin != sender || u.version < 1) return
        val name = u.name.trim()
        if (name.isEmpty() || name.length > MAX_NAME_CHARS) return
        if (u.membersCount !in 2..MAX_MEMBERS) return
        val members = u.membersList.map { GroupMember(it.fingerprint, it.username) }
        if (members.map { it.fingerprint }.toSet().size != members.size) return
        if (members.any { !it.fingerprint.matches(FINGERPRINT) || Username.validate(it.username) != Username.Result.Valid(it.username) }) return
        if (members.none { it.fingerprint == sender }) return

        val existing = store.get(groupId)
        if (existing != null && existing.adminId != sender) return
        val group = Group(groupId, name, sender, u.version, members)
        val me = me().fingerprint
        if (!group.isMember(me)) {
            // Removed: keep history read-only. Unknown group that doesn't include us: ignore.
            if (existing != null) store.applyUpdate(group.copy(left = true), clock.nowMillis())
            return
        }
        store.applyUpdate(group, clock.nowMillis())
    }

    private suspend fun onText(sender: String, groupId: String, t: GroupText) {
        val group = store.get(groupId) ?: return
        if (group.left || !group.isMember(sender)) return
        if (!isUuid(t.messageId) || t.body.isBlank() || t.body.length > MessagingEngine.MAX_TEXT_CHARS) return
        if (store.insertIncomingText(t.messageId, groupId, sender, t.body, clock.nowMillis())) {
            val name = group.members.firstOrNull { it.fingerprint == sender }?.username ?: "Member"
            _notices.tryEmit(GroupNotice(groupId, group.name, name, t.body))
        }
        val receipt = AppMessage.newBuilder()
            .setReceipt(Receipt.newBuilder().setKind(Receipt.Kind.DELIVERED).addMessageIds(t.messageId))
            .build()
            .toByteArray()
        deliver(sender, receipt, tag = null)
    }

    private suspend fun onLeave(sender: String, groupId: String) {
        val group = store.get(groupId) ?: return
        if (group.adminId != me().fingerprint || !group.isMember(sender)) return
        removeMembers(groupId, listOf(sender))
    }

    private suspend fun onReceipt(sender: String, receipt: Receipt) {
        val state = when (receipt.kind) {
            Receipt.Kind.DELIVERED -> DeliveryState.DELIVERED
            Receipt.Kind.READ -> DeliveryState.READ
            else -> return
        }
        receipt.messageIdsList.take(MessagingEngine.MAX_RECEIPT_IDS).forEach { id ->
            // Only the member a copy was addressed to can confirm it.
            if (store.isRecipient(id, sender)) store.setRecipientState(id, sender, state)
        }
    }

    // Helpers

    private suspend fun distribute(group: Group, recipients: Collection<String>) {
        val payload = updatePayload(group)
        recipients.forEach { deliver(it, payload, tag = null) }
    }

    private suspend fun deliver(peer: String, payload: ByteArray, tag: String?) {
        if (!channel.send(peer, payload)) relay.originate(peer, payload, tag)
    }

    private fun updatePayload(group: Group) = wrap(group.id) {
        setUpdate(
            GroupUpdate.newBuilder()
                .setVersion(group.version)
                .setName(group.name)
                .setAdmin(group.adminId)
                .addAllMembers(group.members.map { app.sideping.core.protocol.proto.GroupMember.newBuilder().setFingerprint(it.fingerprint).setUsername(it.username).build() }),
        )
    }

    private fun textPayload(groupId: String, id: String, body: String, sentAt: Long) =
        wrap(groupId) { setText(GroupText.newBuilder().setMessageId(id).setSentAt(sentAt).setBody(body)) }

    private fun wrap(groupId: String, body: GroupMessage.Builder.() -> Unit): ByteArray =
        AppMessage.newBuilder().setGroup(GroupMessage.newBuilder().setGroupId(groupId).apply(body)).build().toByteArray()

    private suspend fun me(): LocalIdentity = identity.observeLocalIdentity().filterNotNull().first()

    private fun isUuid(id: String) = id.length == 36 && runCatching { UUID.fromString(id) }.isSuccess

    companion object {
        const val MAX_MEMBERS = 20
        const val MAX_NAME_CHARS = 50
        private const val TAG = "Groups"
        private val FINGERPRINT = Regex("^[0-9A-F]{64}$")

        /** Relay origin tag for a group copy, so "passed to a relay" can be shown per member. */
        fun relayTag(id: String, peer: String) = "g|$id|$peer"
        fun parseRelayTag(tag: String): Pair<String, String>? =
            tag.split('|').takeIf { it.size == 3 && it[0] == "g" }?.let { it[1] to it[2] }
    }
}
