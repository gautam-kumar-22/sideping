package app.sideping.core.database.entity

enum class ConversationType { DIRECT, GROUP }

enum class MemberRole { MEMBER, ADMIN }

/** How far the user trusts a key. Only [VERIFIED] means an out-of-band fingerprint check happened. */
enum class TrustLevel { UNVERIFIED, VERIFIED, KEY_CHANGED, REVOKED }

/**
 * Delivery states, see docs/DATABASE.md §2. [DELIVERED] must only be set when an
 * authenticated receipt from the final recipient has been stored.
 */
enum class DeliveryState {
    QUEUED,
    SENT_TO_PEER,
    RELAYED,
    DELIVERED,
    READ,
    PENDING_UNKNOWN,
    EXPIRED,
    FAILED,
}

enum class MessageType { TEXT, IMAGE, RECEIPT, CONTROL }

enum class ReceiptType { DELIVERED, READ }

enum class PeerConnectionState {
    DISCOVERED,
    AWAITING_ACCEPTANCE,
    CONNECTING,
    AUTHENTICATING,
    CONNECTED,
    RECONNECTING,
    DISCONNECTING,
    DISCONNECTED,
    FAILED,
}
