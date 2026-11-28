---
title: SidePing privacy policy
permalink: /privacy
---

# SidePing privacy policy

**Effective date:** 28 November 2026

SidePing is an open-source Android app for messaging people nearby without
the internet. This policy explains what the app does with your information.

**The short version:**
- There is no SidePing account, no SidePing server, no advertising and no
  analytics.
- The app has no internet permission.
- Your messages, photos and location go only to the people you choose,
  end-to-end encrypted.
- Everything is stored only on your phone and on theirs.

## 1. Who we are

SidePing is developed by an independent developer and published as open
source at <https://github.com/gautam-kumar-22/sideping>. The developer
("we") never receives your data, because SidePing has no server to receive
it.

## 2. Information we collect

**None.** SidePing does not send any information to the developer or to any
server we run.
- There are no accounts, phone numbers or email sign-ups.
- There is no tracking, crash reporting, analytics or advertising SDK.

## 3. Information stored on your phone

This information is created and kept only on your device:

- **Your username, optional profile photo and status** (Available, Busy or
  Invisible).
- **Your security identity:** a cryptographic key pair. The private key is
  protected by your phone's secure hardware (Android Keystore) and never
  leaves the device.
- **Your contacts:** the people you have connected with, their usernames,
  photos and public keys.
- **Messages, photos, groups, SOS alerts and shared locations** that you send
  or receive.
- **Your settings.**

Stored messages and keys are encrypted on the device. App data is excluded
from Android cloud backups and device-to-device transfers, so it isn't copied
to Google or any other backup service.

## 4. Information shared with other people

SidePing talks directly to other phones running SidePing, over Bluetooth and
Wi-Fi.

**People nearby who run SidePing:**
- While your phone is visible, it broadcasts a random device code that
  changes every 15 minutes.
- It also broadcasts a short tag that only your existing contacts can
  recognise.
- Your name is never broadcast.

**People you connect with:**
- Only after one of you asks to connect and the other accepts do the two
  phones exchange usernames, profile photos and public keys.
- From then on they also exchange your status (Available, Busy or
  Invisible), which goes only to contacts directly connected to you.

**The people you message:**
- Messages, photos, group messages and SOS alerts are end-to-end encrypted
  with the Signal Protocol (libsignal).
- Only the intended recipients can read them.

**Your location** is shared only when you choose to:
- when you start location sharing with chosen contacts, for up to 8 hours,
  which you can stop at any time;
- or when you attach your location to an SOS alert.

SidePing doesn't collect location in the background.

**Relaying (optional, off by default):**
- If you or other people turn on relaying, messages can travel through other
  SidePing phones to reach someone who isn't nearby.
- Relaying phones can't read the messages.
- They can see basic routing details, such as a message's size, its timing
  and an anonymous routing identifier.

Remember that people you send messages to can keep, copy or forward them.

## 5. Google Play services

SidePing uses Google Play services (Nearby Connections) to find and connect to
nearby phones. Google Play services is provided by Google, and its handling
of data is covered by the Google Privacy Policy at
<https://policies.google.com/privacy>. SidePing's message contents are
end-to-end encrypted before they reach Google Play services.

## 6. Permissions and why they are needed

| Permission | Why |
|---|---|
| Nearby devices: Bluetooth and Nearby Wi-Fi | To find and connect to other SidePing phones. |
| Location | Older Android versions require it for Bluetooth and Wi-Fi discovery. It is also used, only while the app is open, for the Location tab, location sharing and SOS when you choose to share your location. |
| Notifications | To tell you about messages, connection requests, shared locations and SOS alerts while the app is closed. |
| Foreground service and "Run at startup" | For the optional "Stay reachable" mode, which keeps SidePing reachable in the background with a visible notification you can stop. |

Photos are chosen with Android's photo picker. SidePing only sees the photos
you pick.

## 7. Keeping and deleting your data

Your data stays on your phone until you delete it.
- You can block contacts in the app.
- Uninstalling SidePing, or clearing its storage in Android settings,
  permanently deletes everything on your phone, including your identity key.

Messages you sent stay on the recipients' phones, under their control.
Because we hold no copy of your data, we can't recover or delete it for you.

## 8. Security

SidePing uses well-reviewed open-source cryptography (libsignal) and the
Android Keystore. No system is perfectly secure. Delivery isn't guaranteed,
and range depends on devices and surroundings.

**SOS isn't a replacement for emergency services:** in an emergency, call
your local emergency number.

## 9. Children

SidePing isn't directed at children under 13, and we don't knowingly collect
information from anyone. We collect no information from any user.

## 10. Changes to this policy

If this policy changes, the new version will be published on this page with a
new effective date. The full history is visible in the project's public
repository.

## 11. Contact

For questions about this policy or about privacy in SidePing, open an issue at
<https://github.com/gautam-kumar-22/sideping/issues>.
