# SidePing

Offline, end-to-end encrypted messaging for Android. Chat, share photos and
location, and send SOS alerts phone to phone over Bluetooth and Wi-Fi. There is
no internet, no account and no server. See `docs/` for the architecture,
threat model and security design.

- **Privacy policy:** <https://gautam-kumar-22.github.io/sideping/privacy>
  (source: `docs/privacy.md`)
- **Report a problem:** <https://github.com/gautam-kumar-22/sideping/issues>
- **SOS isn't a replacement for emergency services.** Delivery isn't
  guaranteed, and range depends on the phones and their surroundings.

**Status:** Stage 6f — Invisible now shows you as offline to connected contacts, a notification when a contact starts sharing their location, a GPS-only Location tab (radar, distance and direction; the map and the INTERNET permission are gone, so the app never uses the internet), wallpaper colours on Android 12+, and a one-page start. Before that, Stage 6e: a six-tab layout (Available, Contacts, Chats, Group, Location, Settings), an Available / Busy / Invisible status shared only with connected contacts, and time-limited live location sharing. Before that, Stage 6d: an *Available* tab that shows which contacts are online nearby, automatic reconnection to contacts using rotating presence tags (no identity is ever broadcast), notifications for connection requests while the app is closed, and restarting after a reboot. Before that, Stage 6 was complete: SOS to contacts (6c), groups by pairwise fan-out (6b), profile pictures and photo messages (6a) — on top of Stage 5 (background operation, notifications, Network Explorer, battery and abuse controls) and Stage 4 (relay and store-and-forward). Groups and SOS use no new cryptography (see `docs/PROTOCOL.md`). Next: security hardening and review before any release. Phones find each other over Nearby
Connections, connect after the receiver accepts, authenticate with a
libsignal-based handshake, compare safety numbers, and exchange end-to-end
encrypted text with delivery/read receipts and retry on reconnect
and, for contacts met before, store-and-forward through opted-in relay phones
(`docs/PROTOCOL.md`, not yet specialist-reviewed).
Two-phone test steps: `docs/DEVICE_TESTING.md`. Signed release and Google Play: `docs/RELEASE.md`.

**Licence:** SidePing is licensed under the GNU Affero General Public License
v3.0 (see `LICENSE`), partly because it links libsignal, which is AGPL-3.0
(see `docs/decisions/ADR-001-secure-messaging-library.md`).

## Build and test

Requires JDK 17 and the Android SDK (platform 36). Unit tests run on JDK 21,
which Gradle downloads automatically on first run (libsignal targets Java 21).

```bash
./gradlew :app:assembleDebug          # build APK
./gradlew :app:testDebugUnitTest      # JVM + Robolectric tests
./gradlew :app:connectedDebugAndroidTest   # device/emulator tests (Keystore, migrations)
./gradlew :app:lintDebug
```

## Layout

```
app/src/main/java/app/sideping/
  core/{common,contacts,database,groups,identity,location,media,messaging,networking,power,profile,protocol,relay,security,signal,settings,sos,transport}
  feature/{onboarding,home,nearby,chat,groups,sos,verify,network,blocked,settings}
  service/   Stay-reachable foreground service, notifications
  navigation/  di/  ui/theme/
app/schemas/   exported Room schemas (commit these)
docs/          ARCHITECTURE, PROTOCOL, THREAT_MODEL, SECURITY, DATABASE, DEVICE_TESTING, RELEASE, decisions/
app/src/main/proto/   wire format (protobuf-lite)
```

## License

Copyright (C) 2026 SidePing contributors

This program is free software: you can redistribute it and/or modify it under
the terms of the GNU Affero General Public License as published by the Free
Software Foundation, version 3.

This program is distributed in the hope that it will be useful, but WITHOUT ANY
WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A
PARTICULAR PURPOSE. See the GNU Affero General Public License for more details.

You should have received a copy of the GNU Affero General Public License along
with this program. If not, see <https://www.gnu.org/licenses/>.
