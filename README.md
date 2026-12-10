# Meshline — offline public mesh chat for Android

Meshline is a native Android prototype for one open public chat room. It uses Bluetooth Low Energy (BLE) discovery and app-managed GATT sessions to exchange messages between phones without internet access or manual Bluetooth pairing.

## What is included

- **One public room:** every Meshline installation uses the same room built into the app.
- **Permanent username:** chosen once during setup, stored on-device and not editable in the UI. Usernames are normalized to lowercase.
- **Editable display name and bio:** people can open a message author's profile and view their public details.
- **Local database:** messages and discovered profile details are stored in Room/SQLite. The visible history retains 1,200 messages, while a separate persistent de-duplication ledger keeps the latest 50,000 seen message IDs so trimming history does not immediately reintroduce old duplicates.
- **Store-and-forward mesh:** newly received messages are de-duplicated by message UUID, saved, and relayed to other connected peers with a hop limit.
- **Peer sync:** when two phones connect, they exchange stored chat history (up to the local 1,200-message retention limit) in small asynchronous batches, along with cached public profiles (up to 500 profiles). Changed profiles are relayed onward with change detection to avoid profile-sync loops.
- **Live-message priority:** newly sent or relayed chat packets use a priority queue, so a large history transfer is less likely to delay new messages. Inbound notification frames are scheduled fairly across connected peers.
- **Background operation:** a user-started connected-device foreground service keeps BLE advertising/scanning active and provides message notifications.
- **No internet permission:** the app manifest does not request `INTERNET`; the chat transport is local BLE only.
- **GitHub Actions APK build:** each push to `main`/`master`, pull request, or manual workflow run builds a debug APK and uploads it as `Meshline-debug-apk`.

## Download the APK from GitHub Actions

1. Create a GitHub repository and upload/push the contents of this project to it.
2. Open the repository's **Actions** tab.
3. Select **Build Meshline Android APK**.
4. Choose **Run workflow** for a manual build, or push a commit to `main`/`master`.
5. Open the successful workflow run and download the **Meshline-debug-apk** artifact.
6. Extract the downloaded artifact ZIP. It contains `app-debug.apk`.
7. Install the APK on Android phones. Android may ask you to allow installation from the browser or file manager you used.

The workflow is in `.github/workflows/android.yml`.

## Build locally

Use Android Studio with Android SDK Platform 36 and JDK 17, or run:

```bash
./gradlew assembleDebug
```

On Windows:

```bat
gradlew.bat assembleDebug
```

The first launcher run downloads Gradle 8.13. The APK is created at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## First launch

1. Create a username and display name. The username must be 3–20 characters using letters, numbers, or underscores.
2. Grant **Nearby devices** permissions.
3. Allow notifications if you want incoming chat alerts.
4. Turn Bluetooth on and tap **Connect** if the mesh has not started automatically.
5. Keep Meshline's foreground-service notification enabled while you want the phone to relay messages.

There is no account server or central username registry. The selected username is immutable in the app on that installation, but two offline users can still independently choose the same username. Each profile also has a separate internal ID so the app can distinguish them.

## How the mesh actually behaves

BLE service-data advertisements (low-power advertising and balanced scanning) are used to find other Meshline installations. This favors battery life over the most aggressive possible scan rate. Each installation advertises a short stable token derived from its local profile ID. The two phones compare these tokens so only one side initiates a GATT session, reducing crossed duplicate connections. Once found, the app creates that session in the background without showing the user a pairing prompt. The connection is an app-managed Bluetooth data session; it is not the same as pairing devices in Android Settings.

A phone can only exchange data with phones within its radio range and with which it has an active BLE session. Messages can move farther when other Meshline phones carry them onward. If A meets B and later B meets C, C can receive A's message through B. If there is no connected chain or the devices never encounter one another, delivery cannot happen. It is **not** a worldwide live server, and the app cannot guarantee instant global delivery.

This prototype keeps a small peer pool per phone to reduce radio contention. In a crowded area, it will not establish a simultaneous connection to every nearby phone. Later encounters and peer synchronization help spread stored messages, but delivery speed depends on device density, BLE range, Android's background behavior, and handset-specific Bluetooth limits.

## Important Android and safety limitations

- Android 12+ requires the Nearby Devices permissions for BLE scanning, advertising, and communication. Android 8–11 require location permission for BLE scans; Android 10–11 also require background location access for background BLE discovery. Meshline does not read GPS location. Android 13+ has a separate notification permission for normal chat notifications.
- Long-running background discovery requires a foreground service, which is why Android displays an ongoing notification. Some manufacturers apply aggressive battery management and may still stop background activity.
- BLE is lower bandwidth and less predictable than an internet connection. This version is designed for short text messages, not media/file transfer.
- Messages are public and are sent as readable application payloads over BLE. **This prototype does not implement end-to-end encryption, verified identity, moderation, spam protection, or a global identity registry. Do not use it for sensitive or private conversations.**
- Bluetooth range is highly variable; walls, crowds, antenna design, phone models, and interference all affect it.
- Notifications can only appear while Android allows the service to run and the user has granted notification permission.

## Current prototype limits

- Android only; minimum Android version is API 26 (Android 8.0).
- Text messages up to 320 characters.
- Each newly created message starts with a 64-hop limit; each relay reduces it to limit endless circulation.
- Local message history is capped at approximately 1,200 entries.
- Peer connections are intentionally capped to a small number per phone. This is a starting point for real-device testing, not a claim of tested planet-scale capacity.
- The repository's GitHub Actions workflow produces a **debug APK**. A release APK/AAB requires a signing key and a separate release workflow.

## Before public release

Test with multiple physical Android phones from different manufacturers and Android versions. In particular, verify simultaneous discovery, GATT connection collisions, service restart after process death, message delivery under packet loss, duplicate suppression, reconnection, battery drain, and notification behavior with the screen off. The BLE mesh should not be described as production-grade or globally real-time until those tests pass.


## CI build note

The GitHub Actions workflow uses the Android SDK preinstalled on GitHub-hosted Ubuntu runners and installs only the required platform packages. It does not request the obsolete SDK package named `tools`.
