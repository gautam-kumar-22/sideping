# SidePing Wire Protocol — v1 (Stage 2: connection + authentication)

> **Review status:** design composed from libsignal primitives by the
> development team. It has **not** been reviewed by a cryptography specialist.
> A review is a release gate (spec §9.3, §12.4). Sections marked ⚠ are the
> main review questions.

## 1. Layers

```
Nearby Connections (BYTES payloads, ≤ 32 KiB)
  └─ Frame (protobuf-lite, ≤ 32 KiB, version-checked before use)
       ├─ Hello      — plaintext, pre-authentication
       ├─ Auth       — libsignal ciphertext carrying AuthPayload
       └─ Envelope   — libsignal SignalMessage carrying an AppMessage (Stage 3)
```

Schema: `app/src/main/proto/sideping/v1/wire.proto`.

## 2. Transport-level privacy

* Advertised endpoint info = `0x02 ‖ 2 random bytes ‖ 8-byte presence tag`
  (§2a). The random bytes are shown as a 4-character **device code**
  (e.g. `3F9A`) so two people can pick each other from the list. Both are
  regenerated when scanning starts and at every 15-minute epoch boundary
  (plus up to 20 s of jitter). Older builds sent `0x01 ‖ 2 random bytes`;
  that form is still accepted, without presence.
* No username, identity key or other stable identifier is advertised.

## 2a. Presence tags (auto-reconnect and online status)

* Each phone has a random 32-byte **presence secret**, stored sealed
  (`presence` table). After the handshake it sends the secret to each
  directly connected contact in `AppMessage.presence`. That message is
  end-to-end encrypted and never relayed.
* While looking for phones it advertises
  `tag = HMAC-SHA256(secret, "SidePing/presence/v1" ‖ epoch_be64)[:8]`,
  where `epoch = floor(unix_ms / 900 000)`.
* A phone holding a contact's secret matches a sighted tag against that
  contact's tags for epochs e−1, e and e+1, which tolerates clock skew. A
  match makes the endpoint **recognised**: the app shows the contact as
  online nearby before any connection exists.
* A match is only a hint. If the handshake then proves a different identity,
  the connection fails ("This device isn't the contact it appeared to be"),
  nothing is committed, and the failure counts towards the endpoint's
  back-off.
* **Auto-reconnect** is on by default and can be switched off:
  * When a recognised contact is sighted, the phone with the smaller
    fingerprint requests at once. The other waits 8 s, which avoids two
    requests crossing.
  * An incoming request whose tag is recognised is accepted without asking
    the user.
  * A connection that drops unexpectedly is retried after 2, 5, 15, 30 and
    60 s (plus the 8 s yield). It then stops until the contact is sighted
    again.
  * Tapping **Disconnect** sends `AppMessage.goodbye` before the link
    closes. On Nearby, the phone waits 500 ms so the message gets out. Both
    phones then mark the contact *manually disconnected*. This is stored
    (`presence.auto_paused`), so it survives restarts.
  * While a contact is marked, neither phone connects or accepts
    automatically. Either person can tap **Connect**, and the other is asked.
    Once that request is accepted, both phones clear the mark and automatic
    reconnection resumes.
  * A declined request also marks the contact, so a later sighting doesn't
    ask again by itself.
  * If the goodbye is lost, the other phone may ask once. The user who
    tapped Disconnect is prompted rather than reconnected.
* **Blocking** someone deletes their secret and generates a new secret for
  this phone. The new secret goes to other contacts when they next connect,
  so the blocked person can no longer recognise this phone.
* Without the secret, a tag can't be linked across epochs. Contacts, and
  anyone a contact leaks the secret to, can recognise the phone for as long
  as it advertises (T24).
* Service id: `app.sideping.v1`; strategy `P2P_CLUSTER`.

## 3. Connection acceptance

1. A user taps a discovered device → `requestConnection`. Recognised
   contacts may also be requested automatically (§2a).
2. Nearby reports the connection on both sides. The requester accepts
   automatically; the other side's user sees "Device 3F9A wants to connect"
   and must accept. Rejecting closes the connection. If the app is in the
   background, this becomes a high-priority notification. Its Accept button
   asks the user to unlock first. A recognised contact's request is accepted
   automatically when auto-reconnect is on.
3. Only after both accept does the handshake start. Transport-level
   acceptance establishes **nothing** about identity.

## 4. Handshake

Both peers have a libsignal identity key pair `IK`, a registration id, a
signed EC prekey `SPK` and a signed last-resort Kyber-1024 prekey `KPK`
(both signed by `IK` exactly as libsignal does it; no one-time EC prekeys yet).

```
A                                                   B
|-- Hello(nonce_A, bundle_A) ---------------------->|
|<--------------------- Hello(nonce_B, bundle_B) ---|
      role: peer with the lexicographically smaller serialized IK is the
      INITIATOR (say A). Equal keys → abort (reflection / talking to self).
A: SessionBuilder.process(bundle_B)       (libsignal verifies SPK/KPK signatures)
A: c1 = encrypt(AuthPayload{T, name_A})    → PreKeySignalMessage
|-- Auth(c1) -------------------------------------->|
                B: check c1.identityKey == bundle_A.identityKey
                B: decrypt(c1) (PQXDH)  → check T
|<------------------------------------- Auth(c2) ---|
                B: c2 = encrypt(AuthPayload{T, name_B}) → SignalMessage
A: decrypt(c2) → check T
both: commit session + identity, mark peer AUTHENTICATED
```

`T` (transcript hash) =
`SHA-256("SidePing/handshake/v1" ‖ u32(len(H_I)) ‖ H_I ‖ u32(len(H_R)) ‖ H_R)`
where `H_I`, `H_R` are the exact serialized Hello frames of the initiator and
responder.

### Why this authenticates both sides

* B can decrypt `c1` only if A performed PQXDH with `IK_A`'s private key
  (libsignal's implicit authentication). `T` inside `c1` covers `nonce_B`, which
  B generated for this connection, so `c1` is fresh (not a replay).
* A can decrypt `c2` only if B holds the private keys for `IK_B` and `SPK_B`
  (required to derive the same session). `T` covers `nonce_A`.
* `T` binds both bundles, so a man-in-the-middle cannot substitute one side's
  bundle without the check failing — unless it substitutes *its own identity*
  on both sides, which is exactly what safety-number verification (§6) detects.

### Staged state

libsignal writes session and identity state while processing/decrypting.
SidePing runs the handshake against a **staged store**: session and identity
writes go to an in-memory overlay and are committed to the database only after
`T` verifies. A replayed or forged handshake therefore cannot overwrite an
existing session. The "Kyber prekey used with base key" record is written
through immediately, so libsignal rejects a replayed `PreKeySignalMessage`
(`ReusedBaseKeyException`) even before the transcript check.

### Limits

* Handshake must complete within **20 s** of the transport connecting.
* At most **4** frames are accepted before authentication; any frame other
  than the next expected one aborts the connection.
* Frames over **32 KiB** are rejected before parsing; frames that fail to
  parse, carry an unknown protocol version, or have out-of-range field sizes
  are rejected after parsing.
* At most **4** simultaneous connections and **3** pending incoming requests.
* Handshake failures disconnect the peer; nothing is persisted.
* An endpoint that fails the identity check 3 times within 10 minutes is
  auto-declined for the rest of that window; at most 10 incoming connection
  requests per minute are considered.
* A peer that authenticates as a **blocked** contact is disconnected
  immediately (it can neither message nor use this phone as a relay).

### ⚠ Review questions

1. Is using a last-resort Kyber prekey + signed prekey (no one-time EC prekey)
   acceptable given every session is set up live, with fresh nonces?
2. Signed prekey / Kyber prekey rotation period and retention of old keys
   (not implemented yet — single key each, generated on first use).
3. Is the role tie-break by identity-key ordering safe against an attacker who
   chooses keys to always become initiator? (Believed harmless: both roles
   require the transcript check.)
4. `Hello` reveals the stable identity key to any device whose connection is
   accepted, which makes the user linkable across encounters. Options: encrypt
   Hello under an ephemeral key exchange, or accept for MVP (current choice).

## 5. Identity, contacts and trust

* A peer's SidePing identity **is** its libsignal identity key. Its fingerprint
  (SHA-256 of the serialized key) is its contact id; the libsignal address is
  `(fingerprint, deviceId = 1)`.
* Usernames arrive inside `AuthPayload`, are validated with the same rules as
  local usernames, and are display-only.
* First authentication creates the contact with trust `UNVERIFIED`
  (trust-on-first-use). Seeing a *different* key under a username already used
  by a verified contact shows a "this may not be the same person" warning.
  True key rotation for the same person needs a signed key-transition message
  (future work).

## 6. Verification

Safety numbers come from libsignal's `NumericFingerprintGenerator`
(version 2, 5200 iterations), with each side's serialized identity key as its
stable identifier. Both phones show the same 60 digits; users compare them in
person and tap **Mark as verified**. QR scanning (`ScannableFingerprint`) is
planned.

## 7. Messaging (Stage 3)

After authentication the only accepted frame is `Envelope`: a libsignal
`SignalMessage` (WHISPER type) in the session committed by the handshake.
Its plaintext is an `AppMessage`:

* `TextMessage { message_id (UUID), sent_at, body ≤ 4000 chars }`
* `Receipt { kind = DELIVERED | READ, message_ids ≤ 100 }`

Rules:

* **At-least-once, deduplicated.** The sender stores every message first
  (`QUEUED`), marks it `SENT_TO_PEER` once the radio accepts it, and resends all
  unconfirmed messages each time the peer reconnects. The receiver deduplicates
  by `message_id` and acknowledges duplicates too.
* **Delivered means the recipient said so.** `DELIVERED`/`READ` are set only
  from a `Receipt` that arrived inside the recipient's own session, for a
  message whose recipient is that peer. A receipt naming someone else's message
  is ignored.
* **Read receipts** are off by default (Settings) and best effort: they are not
  queued if the peer has gone.
* **Expiry.** Unconfirmed outgoing messages stop being retried after 7 days and
  show "Not delivered"; a late authenticated receipt still marks them delivered.
* **Blocking** drops a contact's messages without sending receipts.
* **Abuse limits.** More than 120 frames in 10 s, or more than 5 envelopes that
  fail to decrypt or parse, disconnects the peer. A replayed envelope fails
  libsignal's counter check and is dropped.
* **At rest.** Message bodies are sealed with AES-GCM under the
  Keystore-wrapped data key (`RoomMessageStore`); wire ciphertext is not kept.

### Photos and profile pictures (Stage 6a)

* **Profile pictures** (`ProfilePhoto`): ≤ 24 KiB JPEG, ≤ 512×512, sent only
  to directly connected, authenticated peers (on connect and on change; empty
  = removed). Never sent before authentication or through relays. Received
  pictures from blocked contacts are ignored.
* **Photo messages** (`AttachmentChunk`): the sender re-encodes the picked
  image (≤ 1280 px, ≤ 400 KiB JPEG, EXIF/GPS and all metadata dropped) and
  sends 24 KiB pieces in the peer's session, paced 40 ms apart. Receivers
  accept only `image/jpeg`, the exact piece count/size implied by
  `total_size`, consistent metadata, ≤ 2 photos in progress per peer, a
  2-minute completion window, and a matching SHA-256. The result is decoded
  with dimension/pixel caps and **re-encoded** before storage or display.
* Photos travel **directly only** (never relayed); a photo for a peer that
  isn't connected waits for the next direct connection, then follows the same
  receipt/retry/expiry rules as text.
* Files are stored encrypted (`EncryptedBlobStore`, AES-GCM under the
  Keystore-wrapped data key) in app-private storage.

### Groups (Stage 6b) — pairwise fan-out

Decision (owner, 2026-11-26): no group cryptography. A group message is a
`GroupMessage` encrypted **separately for each member** in the existing 1:1
libsignal session, sent directly or as a relay packet like any other message.

* **Membership** is decided by the group's creator (admin) only. A
  `GroupUpdate` (full state: name, admin, members, version) is accepted only
  if it arrives in the admin's own authenticated session, names that admin,
  and has a higher version than the receiver holds. Max 20 members, name ≤ 50.
  The admin re-sends the current state to each member on every direct
  connection; removed members receive the update that excludes them and their
  copy becomes read-only.
* **Texts** are accepted only from current members of a group the receiver is
  in. Each recipient acknowledges with a normal `Receipt` to the sender; only a
  receipt from the member a copy was addressed to counts ("Delivered to N of M").
* **Members you haven't met** have no session, so copies for them wait
  (`QUEUED`, "not met yet") and are sent when you meet; after that they can
  also be relayed. Retry/expiry rules match 1:1 messages.
* **Leaving**: a member sends `GroupLeave` to the admin and marks the group
  left; the admin removes them and distributes the new state. The admin can't
  leave in this version.
* Not yet: photos and read receipts in groups; forwarding between members who
  haven't met (would need sender signatures — new crypto, needs review).

⚠ Review question 8: a removed member keeps everything received before
removal and could still be sent copies by members whose update is late
(until those members receive the new version).

### SOS (Stage 6c)

Scope (spec §11): alerts among SidePing **contacts** only — not an
emergency-services integration, and the UI says so before and during sending.

* `SosAlert { alert_id, sent_at, note ≤ 200, optional latitude/longitude/
  accuracy, cancelled }` is sent separately to each chosen contact in the 1:1
  session, directly or as a relay packet, with per-contact receipts and resend
  on reconnect (same rules as messages). Resending with `cancelled = true` is
  "I'm safe"; contacts reached only later receive the cancelled state.
* Location is included only when the user switches it on for that alert; it is
  read once (GPS first, works offline) and never tracked.
* Receivers accept alerts only from contacts that aren't blocked, validate
  every field (UUID, note length, coordinate ranges), accept a cancellation
  only from the original sender, and accept at most 5 new alerts per sender
  per hour. One active outgoing alert at a time.
* Stored with note and location sealed (`RoomSosStore`, AES-GCM).

### Status (Stage 6e)

`AppMessage.status` (Available / Busy / Invisible) goes only to directly
connected contacts, after connecting and whenever it changes. It is never
relayed and is forgotten on disconnect. Busy silences this phone's
connection-request and location notifications. *Invisible* (6f) stops
advertising, stops this phone starting automatic connections, and is sent
as `INVISIBLE` so connected contacts show it as offline (contact cards,
chat list and chat header). Messages still flow over an existing link, so
delivery ticks can still reveal presence; this is a display courtesy, not a
guarantee. Older builds ignore the unknown value. Leaving Invisible
reconnects to contacts already in range.

### Live location sharing (Stage 6e)

* Only the user starts a share, choosing which contacts and for how long:
  15 min, 1 h or 8 h, with 8 h the maximum. There is one share at a time,
  and it can be stopped any time.
* `AppMessage.location` (LocationShare) is end-to-end encrypted per contact,
  like all messages.
* While SidePing is open, a fresh fix goes every 2 min to recipients that
  are directly connected. A recipient who connects later gets the latest
  one. The first update and the stop message are also relayed.
* No fixes are taken in the background: there is no background location
  permission. Contacts see the last update with its age.
* Receivers accept shares only from non-blocked contacts and validate the
  id, coordinates and duration. Expiry is measured from the sender's own
  timestamps (`expires_at − sent_at`), so clock skew doesn't extend it, and
  is clamped to 8 h. The latest update per sender is stored sealed and
  purged after expiry.
* The receiver gets one notification per new share (6f; "Shared locations"
  channel, not on each update, never with the coordinates; silent when
  Busy). It is removed when the share stops and opens the Location tab.

### Location tab (6f: GPS only, no map images)

* The 6e OpenStreetMap map was removed with osmdroid and the INTERNET
  permission: SidePing makes no internet requests at all.
* The tab shows a radar with this phone in the middle, scaled to the
  farthest pin (50 m, 100 m, 200 m, 500 m, 1 km, …). It turns with the
  rotation-vector sensor when the phone has one, otherwise north is up.
  Each pin lists distance, compass direction, an arrow, age, accuracy and
  coordinates.
* This phone's own GPS fix is refreshed every 30 s only while the tab is on
  screen, and is shown only here; it is sent only within a share the user
  started. *Open in map app* hands coordinates to another app at the user's
  request; that app's network use is outside SidePing.

## 8. Relay and store-and-forward (Stage 4)

Lets a message reach a **contact you have met before** (so a libsignal
session exists) through other SidePing phones that have opted in to relaying.

### Packet

`RelayPacket` travels inside the hop-by-hop `Envelope` between directly
connected, authenticated peers, so passive radio observers see nothing.
Relays see the outer fields only:

| Field | Purpose |
|---|---|
| `packet_id` | 16 random bytes; deduplication across relays |
| `destination` | routing id = first 16 bytes of `SHA-256("SidePing/route/v1" ‖ fingerprint)` |
| `expires_at` | absolute ms; default now + 48 h, relays clamp to ≤ 72 h from their clock |
| `hop_count`, `hop_limit` | default limit 3, max 5 |
| `ciphertext` | libsignal `SignalMessage` from sender to recipient (≤ 20 KiB) |

There is **no sender field**. The recipient tries each contact's session
until one decrypts (libsignal only commits state on success).

### Relay rules

* Only phones with relay **on** accept packets for others; peers learn this
  from `PeerInfo` on connect. Turning relay off deletes everything carried for
  others and tells connected peers.
* Seen packet ids are remembered until expiry; duplicates are dropped.
* Quotas: 300 packets / 3 MiB total, 50 per neighbour that handed them over,
  30 per destination. When full, new packets are refused (never evicting).
* Delivery: if the destination is directly connected, hand it over and delete
  the copy. Otherwise give a copy to at most 2 other relay-enabled neighbours
  (3 for the originator), never back to the neighbour it came from, with
  `hop_count + 1`; receivers drop packets whose `hop_count > hop_limit`.
* Queues survive restarts; expired packets are deleted.

### End-to-end semantics

* The sender marks a message **"Passed to a nearby phone"** (`RELAYED`) when a
  relay takes a copy — not delivered.
* The recipient deduplicates by message id and answers with a `Receipt`, sent
  directly if connected, otherwise as a relay packet. Only that receipt marks
  the message **Delivered** (§7 rules apply unchanged).
* If sender and recipient later meet directly, unconfirmed messages are also
  resent directly; duplicates are suppressed.

### What a relay can and cannot do

* **Cannot** read or undetectably alter message content (libsignal MAC), or
  fake a delivery receipt (it has no session with the sender).
* **Can** drop, delay or duplicate packets, and see packet size, timing, hop
  count and the destination routing id.

### ⚠ Review questions

5. The routing id is stable per recipient, so relays can link packets for the
   same person across time. Options: rotating pairwise tags with epidemic
   offering to all neighbours.
6. Trial decryption over all contacts costs O(contacts) per packet addressed to
   us; bounded by quotas but worth measuring.
7. `expires_at` and `hop_count` are not authenticated; a relay can extend them
   up to the clamps above.
8. Presence tags (§2a). Three things to review:
   * Is an 8-byte HMAC tag with ±1 epoch acceptance adequate?
   * Should tags be bound to something per session?
   * Is the residual linkability acceptable? Someone who replays a contact's
     tag elsewhere within about 45 minutes can learn which nearby phones
     auto-connect, and so who that contact knows, plus their public
     identity keys from the handshake Hello.

## 9. Versioning

`Frame.version` = 1. Receivers reject other versions. Fields may be added in a
backwards-compatible way; incompatible changes bump the version.
