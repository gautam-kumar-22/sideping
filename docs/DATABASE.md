# SidePing — Local Database

Room over SQLite, one database per device: `sideping.db` in app-private
storage. Schemas are exported to `app/schemas/` and committed; every schema
change requires a version bump, a migration in `core/database/Migrations.kt`,
and a migration test.

## 1. Schema v1 (Phase 1)

Tables required for MVP 1. Relay-queue and attachment tables are deferred to
the phases that need them (added via migrations, not pre-created).

| Table | Purpose | Notes |
|---|---|---|
| `user_profiles` | Local user (`is_self = 1`) and known contacts | `public_key` + `fingerprint`, never private keys |
| `trusted_devices` | Keys seen for a user + verification state | `key_changed_at` drives key-change warnings |
| `conversations` | DIRECT / GROUP | |
| `conversation_members` | Membership history | soft-removal via `removed_at` |
| `messages` | Encrypted payload BLOB + delivery state | `message_id` is globally unique (dedup) |
| `message_receipts` | Delivery/read receipts | `authenticated_receipt` must be true to mark delivered |
| `peer_connections` | Transport-level sightings | Uses rotating `peer_routing_id`, not identity |
| `blocked_users` | Block list | |

### Schema v2 (Stage 2)

Adds `user_profiles.registration_id` (local libsignal registration id) and the
libsignal state tables `signal_identities`, `signal_sessions`, `signal_prekeys`,
`signal_signed_prekeys`, `signal_kyber_prekeys`, `signal_kyber_prekeys_used`.
Session and prekey `record` columns are AES-256-GCM ciphertext under a random
data key that is itself wrapped by the Android Keystore key
(`EnvelopeRecordCipher`, stored in `noBackupFilesDir/keys/`). Contacts reuse
`user_profiles` (`is_self = 0`, `user_id` = fingerprint) and `trusted_devices`.
Migration: `Migrations.MIGRATION_1_2`.

### Schema v3 (Stage 4)

Adds `relay_queue` (packets carried or originated: end-to-end ciphertext,
destination routing id, hop count/limit, expiry, which neighbour handed it
over), `relay_forwards` (which neighbours already got a copy) and `relay_seen`
(packet ids seen, kept until expiry for deduplication). Migration:
`Migrations.MIGRATION_2_3`. Packets for others are deleted on expiry (≤ 72 h)
or when the user turns relay off.

### Schema v4 (Stage 6a)

Adds `user_profiles.photo_hash` (SHA-256 of the current profile picture) and
`attachment_metadata` (one row per photo message: encrypted file key, type,
size, hash; cascades with its message). Picture and photo files are encrypted
in `filesDir/blobs/`. Migration: `Migrations.MIGRATION_3_4`. Note: deleting a
message row does not yet delete its encrypted file (no delete-conversation
feature yet).

### Schema v5 (Stage 6b)

Adds `conversations.membership_version`, `admin_id`, `left_at`,
`conversation_members.display_name`, and `group_message_recipients`
(per-member delivery state of outgoing group messages; cascades with the
message). Group conversations use id `group:<uuid>`. Group state is updated
in place (never `REPLACE`, which would cascade-delete messages). Migration:
`Migrations.MIGRATION_4_5`.

### Schema v6 (Stage 6c)

Adds `sos_alerts` (alert id, sender, direction, sealed protobuf payload
holding note and location, received/cancelled times) and `sos_recipients`
(per-contact delivery). Migration: `Migrations.MIGRATION_5_6`.

### Schema v7 (Stage 6d)

Adds `presence`: this phone's own presence secret (`is_self`) and each
contact's, sealed with `RecordCipher` (AAD `presence|<user_id>`), plus
`last_seen_at`. That column records when a contact was last detected
nearby. It stays on this phone and is written at most once a minute per
contact. Migration: `Migrations.MIGRATION_6_7`.

### Schema v8

Adds `presence.auto_paused` (default 0). It is set when either person tapped
Disconnect or declined a request, and cleared when a connection between them
is accepted again. Migration: `Migrations.MIGRATION_7_8`.

### Schema v9 (Stage 6e)

Adds `shared_locations`: the latest live location each contact shares, with
the payload sealed (AAD `location|<sender>`) and an expiry in this phone's
clock. Also adds `location_share_out`: this phone's own active share
(recipients, start, expiry). Migration: `Migrations.MIGRATION_8_9`.

Preferences (discovery, relay consent, onboarding done) live in DataStore,
not Room, so `user_preferences` is not a table.

## 2. Delivery states

`QUEUED → SENT_TO_PEER → RELAYED → DELIVERED → READ`, plus `PENDING_UNKNOWN`,
`EXPIRED`, `FAILED`. `DELIVERED` may only be set when an authenticated receipt
from the final recipient is stored.

## 3. Migration policy

* `exportSchema = true`; JSON schemas versioned in git.
* No `fallbackToDestructiveMigration()` in release builds.
* `MigrationTest` validates each version with `MigrationTestHelper`.

## 4. Encryption at rest — decision required

| Option | Pros | Cons |
|---|---|---|
| SQLCipher for Android (`net.zetetic:sqlcipher-android`) + Keystore-wrapped passphrase | Whole-DB encryption including metadata; Room-compatible via `SupportOpenHelperFactory` | Native lib size (~3–4 MB/ABI), BSD-style licence + attribution, slight perf cost |
| Field-level: encrypt `encrypted_payload` with Keystore AES-GCM key | No native deps | Metadata (contacts, timestamps) remains plaintext in SQLite |

Message payloads are already ciphertext from the messaging protocol; the
question is protecting metadata and the stored session state. Recommendation:
SQLCipher with a random 256-bit passphrase wrapped by a Keystore AES-GCM key.
