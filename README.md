# Meshline — offline public mesh chat for Android

Meshline is a native Android prototype for one open public room. Phones discover one another and exchange messages directly using Google Nearby Connections. The transport can use Bluetooth/BLE for discovery and peer-to-peer Wi-Fi for higher-throughput data transfer. It does not require an Internet connection, a cloud server, a router, or manual Bluetooth pairing. Google Play services must be installed and up to date on each phone.

## Included features

- **One public room:** every Meshline installation uses the same public room.
- **Permanent username:** chosen once during setup and locked in the app. Usernames are normalized to lowercase. Two offline users can still independently choose the same username because there is no global username registry.
- **Editable profile:** display name and bio can be edited; tapping a message author's name opens their cached public profile.
- **Local database:** messages, profiles, deletion tombstones and seen-message IDs are stored in Room/SQLite.
- **Store-and-forward mesh:** received public messages and profiles are saved, deduplicated and relayed to other connected phones with a hop limit.
- **Sender-only deletion:** only the author can delete their own message in the UI. Deletion tombstones propagate to connected phones and are shared again when offline phones reconnect.
- **Clickable URLs:** common links and domain names are detected in message text and opened by the phone's browser.
- **Image messages:** photos are resized and JPEG-compressed to a maximum of 2 MiB, stored in app-private files, then sent using Nearby's native FILE payload type. A small metadata packet carries the file-payload ID, so the image and its message can arrive independently without being mismatched. The receiver waits until the file transfer completes, copies it into app-private storage, marks the message image ready, and then relays it onward. Only an attachment ID is passed through Android Binder intents.
- **Peer catch-up:** newly connected phones exchange a recent message history, cached public profiles and deletion records. Stored attachment files associated with the history are synchronized too.
- **Automatic connection fallback:** phones normally elect one connection initiator to avoid duplicate requests. If that phone does not discover the other due to scan throttling, the other side tries after a short delay.
- **Connection retry:** failed advertising or discovery operations are retried; connection handshakes have timeouts so a missing callback cannot leave a peer permanently stuck as pending. Failed payload transfers trigger a bounded retry of retained messages and photos.
- **Fast catch-up:** recent chat history is sent before profile and deletion metadata, and frames are paced to avoid flooding the Nearby transfer queue.
- **Notifications:** a foreground service maintains the mesh while active and posts notifications for newly received messages, subject to Android notification permission and background limits.
- **GitHub Actions APK build:** pushes to `main`/`master`, pull requests and manual workflow runs build a debug APK and publish it as `Meshline-debug-apk`.

## Requirements for nearby offline communication

On each phone:

1. Install the same Meshline APK version (both phones must be updated together; older DIY-BLE builds cannot exchange data with the Nearby Connections transport).
2. Turn **Bluetooth ON**.
3. Turn **Wi-Fi ON** as well. Wi-Fi is used for direct peer-to-peer data transfer; the phones do not need to join the same router or have Internet access.
4. Grant the requested **Nearby Devices** permissions. Older Android versions also ask for location and storage permission because Android gates nearby discovery and Nearby file payload access behind them. Meshline does not read GPS coordinates or browse your photo library.
5. Allow notifications if incoming message alerts are wanted.
6. Keep Meshline's foreground-service notification active while the phone should relay messages.
7. Ensure Google Play services is installed and updated. Nearby Connections is provided by Google Play services and is not available on every Android distribution.

Android 10–11 may also require the user to grant **Allow all the time** location permission for background discovery. Android 13+ asks for the Nearby Wi-Fi permission as part of the nearby-device permission group. Android 13+ also uses a separate notification permission for normal chat alerts.

## How the mesh behaves

Nearby Connections handles radio discovery, connection negotiation and transfer. Meshline advertises and discovers with the same application service ID, accepts incoming Meshline peers, and maintains a small pool of peer links. The status strip distinguishes phones recently discovered from peers with an active data link.

When A connects to B, their messages and profiles can sync. If B later connects to C, B can relay the stored messages to C. If there is no connected chain of participating phones, the message cannot travel farther. Meshline is **not** a worldwide live server and cannot guarantee instant global delivery.

The prototype limits simultaneous links to avoid excessive radio contention. In a crowded area it will not connect to every phone at once. Delivery speed depends on the distance between phones, radio conditions, device density, Google Play services, Android background restrictions and handset-specific behavior.

## Build and download the APK

1. Create a GitHub repository and upload/push the contents of this project.
2. Open the repository's **Actions** tab.
3. Select **Build Meshline Android APK**.
4. Choose **Run workflow**, or push a commit to `main`/`master`.
5. Open the successful workflow run and download **Meshline-debug-apk**.
6. Extract the downloaded artifact ZIP; it contains `app-debug.apk`.

The workflow is `.github/workflows/android.yml`. It installs Android SDK Platform 36 and Build Tools 36.0.0, then builds with Gradle 8.14.8, Kotlin Gradle Plugin 2.4.21, KSP2 2.3.15 and JDK 17.

## Kotlin, Room and Gradle compatibility

The Nearby 19.5.1 dependency contains Kotlin 2.4.0 metadata, so the project uses Kotlin Gradle Plugin 2.4.21. The previous build then failed inside Room's KAPT processor: its metadata reader only accepted metadata through 2.3.0. Room's official Kotlin setup recommends KSP, so this project now removes KAPT entirely and runs Room 2.8.5 through KSP2 2.3.15. KSP2 has standalone versioning and supports Kotlin Gradle Plugin 2.2.10 or newer, Gradle 8.13 or newer, and Android Gradle Plugin 8.12 or newer. The build uses Gradle 8.14.8 to avoid the Gradle 8.13 deprecation warning emitted by the previous toolchain.

## Local build

Open the project in Android Studio with Android SDK Platform 36 and JDK 17. The project uses Kotlin 2.4.21 to read the Kotlin 2.4 metadata shipped in Google Play services Nearby 19.5.1. Or use Gradle 8.14.8 from the command line:

```bash
gradle --no-daemon clean assembleDebug
```

The APK is generated at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## Troubleshooting

- **No nearby phones:** confirm both phones run the same Meshline version; enable Bluetooth and Wi-Fi on both; allow Nearby Devices permissions; update Google Play services; open Meshline on both phones and check the status line for advertising/discovery errors.
- **Phone detected but not linked:** keep both apps open for the first connection test. Radio congestion, scan throttling and battery restrictions can delay connection setup.
- **Message is saved locally but not seen on the other phone:** the status line must say a peer is linked before real-time delivery can happen. The message is retained locally and should be included in catch-up sync when a peer link is established.
- **Photo is not sent:** ensure both phones have Wi-Fi enabled and keep both Meshline apps open until the file transfer completes. Photos are compressed to a maximum of 2 MiB and sent as Nearby FILE payloads; failed transfers trigger a limited automatic history/photo retry.
- **Background relaying stops:** keep the Meshline foreground-service notification visible and remove battery restrictions for the app during testing.
- **APK cannot update the installed app:** debug APKs generated by different GitHub runners may have different signing keys. Android may require uninstalling the previous debug build first. Uninstalling clears that phone's local Meshline database and profile, so preserve any information you need before doing so.

## Privacy and security notes

There is no account server or central username registry. Public messages and profiles are stored locally and relayed in plaintext at the Meshline application layer. Nearby Connections encrypts the direct peer link, but this prototype does not implement end-to-end encryption, cryptographic identity verification, moderation, anti-spam controls or a global username reservation system. Do not use it for sensitive or confidential conversations.

## Test status

This revision also removes Room KAPT processing and configures Room 2.8.5 with KSP2 2.3.15, addressing the Kotlin metadata 2.4.0 versus KAPT metadata-reader 2.3.0 failure. It updates the wrapper and GitHub Actions build to Gradle 8.14.8. The previous transport changes remain: Nearby FILE payloads, payload-ID matching, completed-file handling, bounded connection timeouts, retries, and prioritized message history. XML, workflow YAML, project configuration assertions and ZIP integrity checks passed in the development environment. A complete Android Gradle build and tests on multiple physical Android phones are still required before public distribution; this environment does not have an Android SDK or Gradle dependency cache. Static inspection cannot guarantee compatibility with every manufacturer's radio stack or background-service policy.


## Transport requirements

Meshline 1.6.3 uses Google Nearby Connections. Install the same 1.6.3 APK on every phone and keep Bluetooth and Wi-Fi enabled on each device. Wi-Fi does not need an internet connection; Nearby uses peer-to-peer radio links. Google Play services must be installed and up to date. Grant Nearby Devices permissions on Android 13+, and location permissions on older Android versions. On Android 10–11, allow background location for background discovery. On Android 6–12L, image transfer may also request storage permission.

The previous custom-GATT build is not wire-compatible with this Nearby transport. All participating phones must run the same Meshline build. The GitHub Actions 1.6.3 debug APK installs as `com.sanchar.meshline.debug3`, so it can sit beside earlier `com.sanchar.meshline` and `com.sanchar.meshline.debug` installs. The newer `.debug3` test build starts with a separate local profile/database; the previous `.debug2` install remains untouched. Create the same username on each test phone. The debug and release builds use separate Nearby service IDs.
