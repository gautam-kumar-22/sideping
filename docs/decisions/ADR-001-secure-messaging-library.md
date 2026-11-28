# ADR-001: Use libsignal for end-to-end encryption

* **Status:** Accepted (2026-11-25, product owner)
* **Supersedes:** provisional EC P-256 Keystore identity (SECURITY.md §3, Phase 1)

## Decision

SidePing uses **libsignal** (`org.signal:libsignal-android`, Rust core with
Java/Kotlin bindings) for identity keys, session establishment (PQXDH),
message encryption (Double Ratchet) and, later, group messaging (Sender Keys).

Pinned version: **0.106.2** (published 2026-11-05) from Signal's Maven
repository `https://build-artifacts.signal.org/libraries/maven/`. Maven Central
only carries older releases (≤ 0.86.x). Upgrades go through normal review;
libsignal is pre-1.0 and its API changes between minor versions.

## Why

* The most heavily reviewed and deployed secure-messaging protocol implementation.
* Gives forward secrecy, post-compromise security and post-quantum session
  setup without SidePing designing a protocol.
* Native Android support (minSdk 23; we use 26).

## Consequences

### Licence — AGPL-3.0

libsignal is licensed **AGPL-3.0-only**. Distributing SidePing with it means:

* SidePing as distributed must be licensed under AGPL-3.0 (or a compatible
  licence), and the **complete corresponding source** must be offered to every
  user who receives the app (e.g. a public repository linked from the app and
  store listing).
* Proprietary forks or closed-source premium builds are not possible while
  libsignal is linked. Monetization (spec §14) must work with open source
  (e.g. Play Store distribution, paid features in an open codebase).
* Every contributor must agree to AGPL licensing of their contributions.
* **Project licence decided (2026-11-25): AGPL-3.0** — `LICENSE` holds the
  unmodified GNU text. Before the first public release: confirm with legal
  counsel, publish the source repository, and add an in-app "Licences / Source
  code" screen linking to it and listing third-party notices.

### Engineering

* **APK size:** the AAR ships unstripped native libraries (~115–125 MB per ABI
  before stripping). Release builds strip symbols, exclude the
  `libsignal_jni_testing` libraries and desktop natives from `libsignal-client`;
  use App Bundles / ABI splits. Measured with 0.106.2 after stripping:
  `libsignal_jni.so` is 9.0 MB (arm64-v8a), 6.7 MB (armeabi-v7a), 10.5 MB (x86_64);
  the universal release APK is 39 MB, so per-device downloads via an App Bundle
  should be roughly 10–15 MB.
* **Build requirements:** core library desugaring is enabled (required by the AAR).
  libsignal-client classes target Java 21, so JVM unit tests run on a JDK 21
  toolchain that Gradle provisions automatically (foojay resolver); app
  compilation stays on JDK 17. libsignal ships its own R8 keep rules.
* **Identity keys** are libsignal Curve25519 `IdentityKeyPair`s. The serialized
  pair is encrypted with a non-exportable AES-256-GCM key-encryption key in
  Android Keystore and stored in `noBackupFilesDir` (SECURITY.md §3).
* **Offline session setup:** libsignal assumes a server distributes prekey
  bundles. In SidePing, peers exchange bundles (identity key, signed prekey,
  Kyber prekey, optional one-time prekey) directly when they connect, and the
  user confirms identity with a safety number / QR code. **This adaptation must
  be reviewed by a cryptography specialist before release** — notably prekey
  rotation and exhaustion, and replay of bundles by a nearby attacker.
* **Contact verification** uses libsignal's `NumericFingerprintGenerator`
  (safety numbers and scannable QR fingerprints) rather than a home-grown scheme.
* **Store interfaces:** SidePing implements libsignal's `SignalProtocolStore`
  (identity, prekey, signed prekey, Kyber prekey, session, sender key) on top of
  Room, with secrets encrypted at rest (Stage 3).

## Alternatives considered

vodozemac (Apache-2.0), Google Tink + HPKE, OpenMLS. See SECURITY.md §4.
