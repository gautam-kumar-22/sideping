# SidePing — Threat Model (v0.1, Phase 0)

Status: initial draft for review. Must be revisited when the transport and the
secure-messaging library are chosen, and before any public release.

## 1. Assets

| Asset | Where it lives | Impact if compromised |
|---|---|---|
| Identity private key | libsignal key pair, encrypted by a non-exportable Keystore KEK | Impersonation of the user |
| Session/ratchet keys (future) | Library store, wrapped by Keystore key | Decryption of messages in a window |
| Message plaintext | Recipient/sender device only (encrypted at rest — pending) | Privacy breach |
| Contact list / trust records | Room DB | Social graph exposure |
| Routing metadata (future) | Relay queues, radio | Traffic analysis |
| Relay consent / settings | DataStore | Unwanted relaying, battery drain |

## 2. Adversaries

1. **Passive nearby observer** — sniffs BLE/Wi-Fi advertisements and traffic.
2. **Active nearby attacker** — spoofs devices, injects/replays/modifies
   packets, floods connections, runs many identities (Sybil).
3. **Malicious relay** (MVP 2) — honest-looking peer that drops, delays,
   duplicates, reorders or inspects traffic it forwards.
4. **Device thief / forensic examiner** — physical access to an unlocked or
   locked phone, ADB backups, file extraction.
5. **Malicious app on same device** — tries to read app data or abuse IPC.
6. **Supply-chain attacker** — compromised dependency or signing key.

## 3. Trust boundaries

```
 [radio / transport]  ──untrusted bytes──▶  [protocol: framing + size limits]
                                              │ validated envelope
                                              ▼
                                         [security: authenticate + decrypt]
                                              │ authenticated plaintext
                                              ▼
                                         [application / persistence / UI]
```

Nothing crosses from transport into application code without passing protocol
validation and cryptographic authentication. Discovery results are *hints*,
never identity.

## 4. Threats and mitigations (STRIDE-oriented)

| # | Threat | Phase | Mitigation | Status |
|---|---|---|---|---|
| T1 | Spoofing: attacker advertises a victim's username | 1–2 | Usernames are display-only; identity = key fingerprint; QR/fingerprint verification; key-change warnings | Design ✔, fingerprint display ✔, verification Stage 2 |
| T2 | MITM during session setup | 2 | libsignal PQXDH + safety-number/QR verification | Library chosen (ADR-001); offline bundle exchange needs review |
| T3 | Tampering with messages in transit/relay | 2–4 | libsignal Double Ratchet (authenticated encryption); reject on auth failure | Library chosen |
| T4 | Replay of old messages/receipts | 3–4 | Unique message IDs, persistent dedup table, expiry, protocol counters | Schema has `message_id` unique key |
| T5 | Repudiation of delivery by relay | 4 | Only receipts inside the recipient's own session, for that recipient's message, mark "delivered" | Implemented (Stage 3) |
| T6 | Info disclosure: discovery leaks stable identity | 2 | Random device code regenerated per advertising session; no username before auth; Hello still reveals identity key to accepted peers (PROTOCOL.md §4 ⚠4) | Partly done |
| T7 | Info disclosure: local DB/backup extraction | 1+ | `allowBackup=false`, extraction rules exclude all; app-private storage; encryption at rest | Backup ✔, at-rest encryption pending decision |
| T8 | Info disclosure: logs/crash reports | 1+ | No plaintext/keys in logs; release builds strip debug logs | Policy ✔, lint check TODO |
| T9 | DoS: oversized/malformed packets | 2 | Hard size caps before parsing; bounded parsers; fuzz tests | Pending |
| T10 | DoS: connection flooding / Sybil | 2–5 | 4 connections, 3 pending requests, 10 requests/min, back-off after 3 failed handshakes, 60 frames/10 s, user-accept for new peers, blocked contacts refused | Implemented (Stage 5) |
| T11 | Relay storage exhaustion | 4 | 300 packets / 3 MiB total, 50 per neighbour, 30 per destination, refuse-when-full, ≤ 72 h TTL, hop limit 3 (max 5) | Implemented (Stage 4) |
| T19 | Visibility on by default exposes a device code to nearby scanners | 5 | Code is random per scanning session and carries no identity; advertising only while looking for phones or Stay reachable is on; one-tap off (owner decision 2026-11-26) | Accepted |
| T12 | Unwanted relaying / battery drain | 1+ | Relay off by default, separate consent, visible status and usage, turning off deletes carried packets | Implemented |
| T18 | Relay traffic analysis (who receives what) | 4 | No sender field; hop-by-hop encryption hides packets from radio observers; stable destination routing id still visible to relays (PROTOCOL.md §8 ⚠5) | Partly mitigated |
| T13 | Identity key extraction | 1 | Key pair encrypted by a non-exportable Keystore KEK (StrongBox when available); no backup | ✔ |
| T16 | Handshake replay / session overwrite by nearby attacker | 2–3 | Fresh nonces in transcript hash, staged store commit, libsignal reused-base-key check, frame/time limits | Implemented; needs specialist review |
| T17 | AGPL non-compliance (legal) | release | Project is AGPL-3.0 (`LICENSE`); publish complete source; in-app source link; legal review | Partly done |
| T14 | Malicious attachment / image | 6a | JPEG only, piece/size/count checks, SHA-256, dimension and pixel caps, decode-and-re-encode before storage/display, never executed or opened externally | Implemented |
| T20 | Photo metadata leak (e.g. GPS in EXIF) | 6a | Sender re-encodes pixels only; no metadata is ever sent | Implemented |
| T21 | Group membership forgery / rollback | 6b | Updates only from the admin's authenticated session, strictly increasing version; texts only from current members; per-member receipts | Implemented |
| T22 | Fake, spammed or spoofed SOS | 6c | Contacts only (authenticated session), blocked dropped, 5 new alerts/sender/hour, cancel only by the original sender, field validation; UI states SOS is not emergency services | Implemented |
| T23 | Location exposure via SOS | 6c | Off by default per alert, one-shot (no tracking), only to chosen contacts, end-to-end encrypted, encrypted at rest, lock screen shows no details | Implemented |
| T24 | Tracking via presence tags | 6d | The tag is an HMAC under a secret held only by contacts, rotated every 15 min together with the device code; blocking replaces the secret; auto-reconnect can be turned off. Residual risks: (a) any contact, or anyone they leak the secret to, can recognise you nearby while you advertise; (b) Nearby's own endpoint ids and Bluetooth addresses are outside our control | Implemented, review pending (PROTOCOL Q8) |
| T25 | Replayed presence tag (impersonating a contact to trigger auto-connect) | 6d | A tag is only a hint: the handshake must prove the same identity or the connection fails with nothing stored, and failures count towards back-off. Residual risk: the attempt itself shows the replayer that you know that contact, and the handshake reveals your public identity key | Implemented, review pending |
| T26 | Accepting a stranger from a notification | 6d | The lock screen shows only "Connection request"; Accept asks to unlock first; identity is still checked and shown as "not verified" | Implemented |
| T27 | Location exposure via live sharing | 6e | Off until the user starts a share; chosen contacts only; at most 8 h, stoppable; end-to-end encrypted; sealed at rest and purged on expiry; no background location collection | Implemented |
| T28 | Map tile requests reveal viewed areas and IP to OpenStreetMap | 6e | Removed in 6f: no map images, no INTERNET permission; the Location tab works from GPS alone. *Open in map app* is an explicit hand-off to another app | Mitigated (removed) |
| T29 | Invisible status gives a false sense of hiding | 6f | Not advertising, no automatic connections, and connected contacts display you as offline. Residual risk: an existing link still delivers messages, so delivery ticks reveal you are reachable; the UI calls it "look offline", not "hidden" | Implemented |
| T15 | Compromised dependency | all | Version catalog pinning, dependency scanning in CI | CI TODO |

## 5. Explicit non-guarantees (must appear in user-facing docs)

* No delivery guarantee when no path or future encounter exists.
* No protection if an endpoint device is fully compromised.
* Relays can drop or delay messages.
* Metadata (size, timing, hop count) is not fully hidden from relays/observers.
* One identity ≠ one human.
* No guarantee of background operation on all OEMs.

## 6. Review triggers

Re-run this model when: a transport is selected; a crypto library is selected;
relay/mesh work begins; group messaging begins; any new data leaves the device.
