# Releasing SidePing on Google Play

App ID: `app.sideping`. It can't change after the first upload.

## 1. Create your upload key (once)

Run this yourself and type the passwords when asked. Nobody else should know
them.

```
mkdir -p ~/keys
keytool -genkeypair -v -keystore ~/keys/sideping-upload.jks -alias upload \
  -keyalg RSA -keysize 4096 -validity 10000
```

Back up `sideping-upload.jks` and its password somewhere safe, such as a
password manager plus an offline copy.

- With Play App Signing, Google keeps the key that actually signs the app for
  users.
- This upload key only proves that uploads come from you. If you lose it,
  Google can reset it, but that takes time.

## 2. Point the build at it

```
cp keystore.properties.example keystore.properties
chmod 600 keystore.properties
```

Then fill in `keystore.properties`.

- Both the file and the `.jks` are listed in `.gitignore`.
- Never commit them or put them in the public source repository.

## 3. Build

```
./gradlew clean bundleRelease assembleRelease
```

This produces two files:

- `app/build/outputs/bundle/release/app-release.aab`: upload this to Play.
- `app/build/outputs/apk/release/app-release.apk`: install this on test
  phones.

Keep the matching `app/build/outputs/mapping/release/mapping.txt`. You need it
to read crash reports, and Play accepts it next to the bundle.

**Before the first upload, test the release APK on two phones.** Release builds
are shrunk by R8, which can break code that debug builds never exercise. Run
DEVICE_TESTING.md steps 1–20 and 75–81 at least.

Each new upload needs a higher `versionCode` in `app/build.gradle.kts`.
`versionName` is the version users see.

## 4. Play Console checklist

**Account and testing**

1. **Developer account:** pay the one-time fee and complete the identity
   checks.
2. **Closed test first:** new personal accounts need at least 12 testers
   opted in for 14 days before they can apply for production.

**Store listing**

3. **Create the app.**
   - Name: SidePing.
   - Category: Communication.
   - Free.
   - Accept Play App Signing when asked.
4. **Privacy policy URL (required).**
   - There is no account and no server.
   - Messages, photos and location go only to the contacts the user chooses,
     end-to-end encrypted, directly or through phones that opted in to
     relaying.
   - Everything is stored only on the phones involved.
   - Nearby discovery uses Google Play services (Nearby Connections).
5. **Listing text must say that SOS doesn't replace emergency services** and
   that delivery isn't guaranteed. Claim no fixed range.

**Declarations**

6. **Data safety form.**
   - SidePing sends nothing to the developer or any server.
   - Google's guidance treats end-to-end encrypted, user-to-user data as not
     "collected", so the likely answer is "No data collected or shared".
   - Check this against Google's current guidance, and mention that Google
     Play services is used for nearby discovery.
7. **Permissions.**
   - Location is foreground only, used to find nearby phones on older Android
     versions and for user-started location sharing and SOS.
   - Nearby devices and notifications are also declared.
8. **Foreground service declaration.**
   - Type: `connectedDevice`, for "Stay reachable".
   - Explain that the user starts it, it keeps nearby connections so messages
     and requests arrive, and its notification has a Stop button.
   - Play asks for a short video showing it working.
9. **Content rating questionnaire.**
   - Users can talk to each other and share photos and location.
   - Blocking exists. Play may expect a way to report abuse; consider adding
     one before production.
10. **Target audience:** adults, or 13 and over. Avoid "children", which brings
    extra rules.

**Licence**

11. libsignal is AGPL-3.0, so the full SidePing source code must be publicly
    available, for example on GitHub. Link to it from the listing or the app.
    Never publish `keystore.properties` or the `.jks` file.

## 5. Before production

- Complete the security review planned in the README.
- Run the instrumented tests (`./gradlew connectedDebugAndroidTest`) on a real
  phone; they have not been run yet.
