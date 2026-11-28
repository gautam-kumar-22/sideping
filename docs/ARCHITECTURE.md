# SidePing — Architecture (Phase 0/1 baseline)

Source of truth for product requirements: the SidePing Master Specification
(save it as `docs/PRD.md`). This document records how the code is organised
today and which decisions are still open.

## 1. Repository state at Phase 0

The repository was empty when work started (no code, no build, no git). Phase 1
creates the project from scratch.

Toolchain found on the development machine and used as the baseline:

| Item | Version |
|---|---|
| JDK | 17 |
| Gradle | 8.14.3 (wrapper) |
| Android Gradle Plugin | 8.11.0 |
| Kotlin | 2.1.20 (+ KSP 2.1.20-2.0.1) |
| compileSdk / targetSdk | 36 |
| minSdk | 26 (proposed — see open decisions) |

## 2. Module layout

Phase 1 uses a **single Gradle module (`app`)** with strict package boundaries.
Splitting into Gradle modules (`core:*`, `feature:*`) adds build overhead with
little value while the codebase is small; packages are laid out so that each
can be lifted into its own module without changes once transport and security
work starts (planned for Stage 2).

```
app/src/main/java/app/sideping/
  SidePingApp.kt            Hilt application
  MainActivity.kt           Single activity, hosts Compose navigation
  navigation/               Nav graph and routes
  core/
    common/                 Clock, dispatchers, result types
    database/               Room DB, entities, DAOs, migrations
    identity/               Identity model, repository, key-store abstraction
    settings/               DataStore-backed user settings (discovery, relay)
    transport/              PeerTransport interface + NearbyConnectionsTransport
    protocol/               Wire frames (protobuf-lite) + authentication handshake
    signal/                 libsignal stores (Room, encrypted) + local prekeys
    networking/             PeerConnectionManager: discovery, acceptance, limits
    contacts/               Contacts, trust, safety numbers
    security/               Keystore key wrapping, record encryption
    messaging/              Messages, receipts, retry (MessagingEngine, encrypted store)
    relay/                  Store-and-forward router and queue
    power/                  Battery monitor (low-battery pause)
  feature/
    onboarding/             Onboarding flow (UI + ViewModel)
    home/                   Home shell: Chats / Nearby / Profile tabs
    nearby/                 Nearby list, permissions, accept/decline
    verify/                 Safety-number verification
    chat/                   Conversation screen
    network/                Network Explorer
    blocked/                Block list
  service/                  ReachableService (foreground, connectedDevice), notifications
    settings/               Visibility and relay controls
  di/                       Hilt modules
```

### Dependency rules

```
feature/*  ──▶ core/identity, core/settings, core/database (via repositories)
core/identity ──▶ core/database, core/common
core/transport ──▶ core/common            (never depends on identity/security)
core/database ──▶ core/common
```

* UI (Compose) never talks to DAOs directly; ViewModels use repositories.
* Transport never decides trust. Future `security`/`protocol` packages
  authenticate and validate before anything reaches application code.
* Nothing in `core/` depends on `feature/`.

## 3. Key Phase 1 design choices

| Concern | Choice | Notes |
|---|---|---|
| UI | Jetpack Compose + Material 3 | Single activity |
| State | ViewModel + `StateFlow` | Unidirectional data flow |
| DI | Hilt | |
| Persistence | Room (schema exported to `app/schemas`) | Migrations required for every change |
| Preferences | DataStore (Preferences) | Discovery and relay flags |
| Identity key | libsignal `IdentityKeyPair`, wrapped by a Keystore AES-GCM KEK | See `SECURITY.md` §3, ADR-001 |
| E2E encryption | libsignal 0.106.2 (AGPL-3.0) | ADR-001 |
| Backups | Disabled (`allowBackup=false`, extraction rules exclude everything) | Prevents exporting DB/keys |
| Transport | Interface only | Implementation chosen after the spike (`TRANSPORT_SPIKE.md`) |

## 4. Open decisions (need owner sign-off)

1. ~~Secure messaging library~~ — **decided: libsignal** (ADR-001). Project
   licence: AGPL-3.0 (`LICENSE`).
2. **Database encryption at rest** — SQLCipher for Android vs. field-level
   encryption with a Keystore-wrapped key. See `DATABASE.md` §4.
3. **minSdk** — 26 is proposed (Keystore EC keys, java.time). Raising to 29+
   simplifies Bluetooth/Wi-Fi permission handling; lowering widens reach.
4. ~~Transport~~ — **decided: Nearby Connections** (owner, 2026-11-25), behind
   `PeerTransport`; phones without Play services are unsupported for now. The
   physical-device spike is replaced by the two-phone checks in DEVICE_TESTING.md.
5. ~~Serialization~~ — **decided: Protocol Buffers lite** (owner, 2026-11-25).
6. **Username uniqueness** — usernames are display-only and *not* unique
   (no central registry). Identity is the key fingerprint. UI must never
   present a username as proof of identity.

## 5. Background operation (Stage 5)

* Without *Stay reachable*, discovery and advertising stop when the app leaves
  the foreground; connections already open stay until the OS ends them.
* *Stay reachable* starts `ReachableService`, a foreground service of type
  `connectedDevice` with a persistent notification and a Stop action. It is only
  started while the app is visible (Android background-start rules) and is not
  restarted after force-stop. In the background, discovery runs 30 s every
  2 minutes; advertising and connections stay on.
* Google Play requires a foreground-service type declaration (connected
  device) with a justification video before publishing.
* Low battery (≤ 15 %, not charging; user-switchable) pauses discovery,
  advertising and relaying for others; connections stay.
