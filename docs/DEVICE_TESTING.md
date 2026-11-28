# Device test steps (Stages 2–6d)

What this checks: two phones find each other without internet, connect only
after the receiver accepts, prove each other's identity with the libsignal
handshake, and show matching safety numbers.

## Setup

1. Build: `./gradlew :app:assembleDebug`
2. Install on each phone (USB debugging on):
   `adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk`
   (`adb devices` lists serials.)
3. On both phones: **turn on airplane mode, then turn Bluetooth and Wi-Fi back on**
   (no internet, radios available), and turn **Location** on.
4. Both phones need Google Play services.

## Steps and expected results

| # | Do | Expect |
|---|---|---|
| 1 | Complete onboarding on both (names e.g. `alice`, `bob`) | Relay off; fingerprint shown in Settings |
| 2 | Phone A: Nearby tab → *Allow and look for phones*; grant Nearby devices and Location (Approximate is fine) | "Looking for nearby SidePing phones…"; chip "Looking for phones: on" |
| 3 | Phone B: same, with *Visible to others* on | B shows "Others see this phone as device XXXX" |
| 4 | Phone A | Lists "Device XXXX" matching B's code — **no name yet** |
| 5 | A: tap *Connect* | A: "Connecting…"; B: "Wants to connect with you" |
| 6 | B: tap *Decline* | A: "Connection failed"; no contact on either phone |
| 7 | A: *Try again*; B: *Accept* | Both briefly "Checking identity…", then "Connected · identity not verified yet" with the other's username |
| 8 | Either: *Verify* | Both phones show the **same 60-digit number** |
| 9 | Tap *Numbers match — mark as verified* | Verified badge; Chats tab lists the contact as Verified |
| 10 | Kill and reopen the app | Contact and verified state still there |
| 11 | Press Home while looking for phones | Discovery stops (other phone stops seeing you); reopen → resumes |
| 12 | Turn *Visible to others* off on B, look again on A | A no longer finds B; B can still connect to A |
| 13 | Deny permission on first prompt; deny again | "Open settings" button appears; app doesn't crash |

## Stage 3 — messaging (after steps 1–7)

| # | Do | Expect |
|---|---|---|
| 14 | A: Nearby → *Message* on B; send "hello" | A: "Delivered" under the bubble; B: message appears (Chats tab shows unread badge if not open) |
| 15 | B replies | A receives it; B sees "Delivered" |
| 16 | B: Settings → *Read receipts* on; A sends; B opens the chat | A's bubble changes to "Read" |
| 17 | Disconnect (or B stops looking). A sends "later" | A: "Waiting to send" |
| 18 | Reconnect (Connect + Accept) | "later" arrives on B once; A shows "Delivered" |
| 19 | Kill and reopen both apps | All messages and states still there |
| 20 | B: chat menu → *Block*; A sends | B receives nothing; A stays at "Sent · not confirmed" |
| 21 | B: *Unblock* | B can message A again (messages A sent while blocked are not redelivered automatically unless A reconnects) |

## Stage 4 — relay (needs three phones: A, B, C)

Prerequisite: A and C have connected at least once (steps 1–7), so they are
contacts. Turn **Relay messages for others** on in Settings on **B** only.

| # | Do | Expect |
|---|---|---|
| 22 | A and C disconnect and stay apart (C stops looking). A connects to B | — |
| 23 | A messages C | A: "Passed to a nearby phone"; B Settings: "Carrying 1 message(s)"; B sees no text anywhere |
| 24 | A stops looking. C connects to B | C receives A's message; B's count goes to 0 |
| 25 | A reconnects to B | A's message shows "Delivered" (C's receipt came back via B) |
| 26 | Turn relay off on B while it carries something | Count resets to 0; A's new messages stay "Waiting to send" |
| 27 | Kill and reopen B while carrying | Still carrying after restart |
| 28 | A messages a contact never met via B | Stays "Waiting to send" (relay needs a past meeting) |

## Stage 5 — background, notifications, explorer, battery

| # | Do | Expect |
|---|---|---|
| 29 | Fresh install: onboarding → Nearby | *Visible to others* is **on** by default |
| 30 | Nearby: turn on *Stay reachable when closed* (allow notifications if asked) | Persistent "SidePing is reachable" notification with **Stop** |
| 31 | Press Home on A; B looks for phones | B still finds A (may take up to ~2 min: A scans in 30 s bursts every 2 min but advertises continuously) |
| 32 | B messages A while A's app is closed | A gets a message notification; lock screen shows only "New message"; tapping opens the chat |
| 33 | Notification **Stop** | Notification disappears; setting turns off; A stops being found once closed |
| 34 | Home → Network icon | "This phone" status, phones around with identity/relay status; connected peers show "Direct (1 hop)" |
| 35 | Settings → Relay on → *Pause relaying* | Explorer shows "Paused by you"; carried count kept |
| 36 | Battery ≤ 15% and unplugged (or use `adb shell dumpsys battery set level 10; adb shell dumpsys battery unplug`) | "Paused: battery low"; connections stay. Restore with `adb shell dumpsys battery reset` |
| 37 | Chat menu → Block; Settings → Blocked contacts → Unblock | Blocked contact can't connect ("Blocked contact"); unblock restores |

## Stage 6a — profile pictures and photos

| # | Do | Expect |
|---|---|---|
| 38 | Profile tab → *Add photo*, pick a picture | Your avatar appears (cropped square) |
| 39 | Connect A and B | Each sees the other's picture in Nearby, Chats and the chat header; before the identity check only a letter placeholder |
| 40 | A changes / removes the photo while connected | B updates / falls back to the letter |
| 41 | In a chat, tap the image icon, pick a photo | Photo bubble; "Delivered" after a moment; B sees it; tap opens full screen |
| 42 | Send a photo while apart, then reconnect | Shows "Waiting to send", then delivers once connected (not via relays) |
| 43 | Send a photo taken with location on | (Optional, adb) the received file has no GPS data: SidePing re-encodes before sending |

## Stage 6b — groups (three phones: A, B, C)

| # | Do | Expect |
|---|---|---|
| 44 | A connects to B and C. Chats → *New group*, name it, pick B and C | Group appears on all three phones with 3 members |
| 45 | B sends a message in the group (B and C have met too) | A and C receive it with "bob" as sender; B sees "Delivered to all" |
| 46 | New phones B and C that have **not** met: B sends | A receives; B shows "Delivered to 1 of 2" and C's copy waits; after B and C connect, C receives it |
| 47 | A: group info → *Rename*, *Add members*, *Remove* C | Changes appear for members; C sees "You're no longer in this group" and can't send |
| 48 | B: group info → *Leave group* | A and C see B removed |
| 49 | With relay on a fourth phone: A messages the group while C is away but reachable via the relay | C gets it via the relay; A eventually shows it delivered |

## Stage 6c — SOS (A sends; B and C are A's contacts)

| # | Do | Expect |
|---|---|---|
| 50 | A: home → **SOS** | Red notice: reaches SidePing contacts only, not emergency services |
| 51 | *Send SOS…* → keep all contacts, add a note, turn *Include my location* on, *Send SOS* | "Getting your location…", then "SOS sent"; card shows "Delivered to N of M" rising |
| 52 | On B (app closed or open) | High-priority "SOS from alice" notification; lock screen shows only "SOS alert from a contact"; home banner; SOS screen shows note, coordinates and *Open in map app* |
| 53 | Indoors with no GPS fix | After ~15 s: "SOS sent without location" |
| 54 | C is away; A sends; later C connects (or via a relay phone) | C receives it then; A's count updates |
| 55 | A: *I'm safe — cancel SOS* | B and C see "alice is safe"; a contact reached only afterwards sees it as already safe |
| 56 | Try sending a second SOS while one is active | Not possible until cancelled |

## Stage 6d — Available tab, auto-reconnect, background requests (A and B)

Install the new build on both phones. A and B must have connected once
**with this build**, so that they exchange presence secrets.

| # | Action | Expected |
|---|--------|----------|
| 57 | Open SidePing on both phones | Both start looking for phones without tapping anything. The new **Available** tab lists *Your contacts* and *Other phones nearby* |
| 58 | A and B connect once by hand, then both swipe SidePing away and open it again | Within about 30 s they reconnect on their own, with no Accept prompt. Available shows the other as "Online · connected" with a green dot |
| 59 | Walk B out of range (or turn B's Bluetooth and Wi-Fi off for 20 s, then on) | A shows "Connection lost · reconnecting…", then "Online · connected" again once B is back. If B stays away, A eventually shows "Not nearby · last seen N min ago" |
| 60 | On A, tap **Disconnect** on B, and wait a few minutes (also try closing and reopening both apps) | Neither phone reconnects or asks by itself. Both show "Disconnected · tap Connect to ask them" |
| 60b | On B, tap **Connect** on A | A gets an Accept/Decline prompt (a notification if A is closed). Accept and they connect. Then step 59 (going out of range) reconnects automatically again |
| 61 | Turn off *Reconnect to contacts automatically* on A | B still shows as "Online nearby" on A, but A doesn't connect until you tap Connect |
| 62 | A third phone C (never met A) looks for phones near A | C appears under *Other phones nearby* on A as "Device XXXX · Online now", never by name |
| 63 | A has SidePing closed (Stay reachable on, notifications allowed); C taps Connect on A | A gets a "A nearby phone wants to connect" notification with Accept/Decline. Accept on the lock screen asks to unlock first. The request also expires after 60 s |
| 64 | Restart phone A (Stay reachable on), and don't open SidePing | The "SidePing is reachable" notification returns after boot, and B reconnects to A |
| 65 | On A, block B | B no longer shows A as online nearby, and doesn't auto-connect to A |

## Stage 6e — new layout, status, map

| # | Action | Expected |
|---|--------|----------|
| 66 | Open the app | Six tabs: Available, Contacts, Chats, Group, Map, Settings. Available shows "Available Devices", a refresh button, your status, and "Looking for devices…" with a pulsing red dot. With nobody around: "No Available Devices" and "Swipe down to refresh" |
| 67 | Swipe down, or tap refresh | Spinner; the list is rebuilt; existing connections stay up |
| 68 | A sets status to Busy (A and B connected) | B shows A with an orange dot and a "Busy" chip. A gets no notification when C sends a request, but the request still shows on Available |
| 69 | A sets Invisible | C (not connected) can no longer find A; B stays connected |
| 70 | Map → Share my location → B, 15 min (allow location) | B's Map shows A's pin and "updated just now". With B's own location known, the list shows the distance and direction |
| 71 | Keep A open for 2+ minutes while walking | B's pin moves. Close A: B's pin stays, with its age growing |
| 72 | A taps Stop sharing (or waits for expiry) | A's pin disappears on B |
| 73 | (Removed in 6f: there are no map images any more; see step 79) | — |
| 74 | Settings tab | Profile and photo at the top; Look for phones, Visible, Stay reachable, Auto-reconnect; Network explorer and Blocked contacts at the bottom. The SOS button is on the Chats tab |

## Stage 6f — Invisible, location notices, GPS view, one-page start

| # | Action | Expected |
|---|--------|----------|
| 75 | A and B connected; A sets Invisible | On B, A turns grey in Contacts and Chats and the chat header no longer says "Connected nearby". C can't find A |
| 76 | A (still Invisible) moves out of range and back | A doesn't reconnect by itself. A sets Available: A and B reconnect within ~10 s |
| 77 | A shares location with B while B's app is closed | B gets one "A is sharing their location with you" notification (no coordinates). Tapping it opens the Location tab. A stopping removes it |
| 78 | Location tab on both, outdoors | Radar with you in the middle and the other as a green dot; the distance and direction in the list match reality roughly; turning the phone turns the radar |
| 79 | Airplane mode with Bluetooth and Wi-Fi back on | Location tab still works fully (GPS only) |
| 80 | Android 12+: change wallpaper | SidePing's colours follow it; online/busy/SOS colours stay green/orange/red |
| 81 | Fresh install | One page with a username field, the relay switch (off) and Get started. Tapping it opens the Available tab; your fingerprint is under Settings |

## Report back

For any failure, please note: phone models + Android versions, step number,
what you saw, and logs from:

```
adb -s <serial> logcat -d -s PeerConnections NearbyTransport AndroidRuntime
```

Logs never contain message content or keys; they may contain Nearby status codes.

## Known limits (expected, not bugs)

* In the background, discovery and relaying run only while *Stay reachable* is on; force-stop, some OEM battery managers or Doze can still stop them.
* Max 4 connections and 3 pending requests per phone.
* Relay only reaches contacts you have met before; relayed copies expire after ≤ 3 days.
* A relay delivers only when phones meet; delivery can take hours or never happen.
* After a reboot, some phones (and Android's own rules on a few versions) may not allow SidePing to restart in the background until you open it once.
* "Online" only means detected nearby right now. Contacts further away can't be seen as online.
* Not tested here: phones without Play services (unsupported), emulators (no radios).
