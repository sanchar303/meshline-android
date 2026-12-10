# Meshline

**An experimental offline public chat for Android, built around nearby peer-to-peer connections.**

Meshline is a native Android app with one shared public room. Nearby phones running Meshline can discover one another, exchange messages and photos, and pass stored messages onward when they later meet other Meshline phones. The goal is to make simple public communication possible when an Internet connection is unavailable.

> **Project status:** experimental preview. Meshline is not a production-ready emergency communications system. Delivery, background operation, battery use, and compatibility must be tested on real devices before anyone relies on it.

[![Android](https://img.shields.io/badge/Platform-Android-3DDC84?logo=android&logoColor=white)](https://www.android.com/)
[![Minimum SDK](https://img.shields.io/badge/Android-8.0%2B-blue)](https://developer.android.com/about/versions/oreo)
[![Kotlin](https://img.shields.io/badge/Language-Kotlin-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Build](https://github.com/sanchar303/meshline-android/actions/workflows/android.yml/badge.svg?branch=main)](https://github.com/sanchar303/meshline-android/actions/workflows/android.yml)

## Contents

- [What Meshline does](#what-meshline-does)
- [How offline delivery works](#how-offline-delivery-works)
- [Download and install](#download-and-install)
- [First launch](#first-launch)
- [Permissions and device requirements](#permissions-and-device-requirements)
- [Build from source](#build-from-source)
- [GitHub Actions](#github-actions)
- [Privacy and security](#privacy-and-security)
- [Current limitations](#current-limitations)
- [Report a problem](#report-a-problem)
- [License](#license)

## What Meshline does

- **One public room:** every installation joins the same open room, named **Public Lounge**.
- **Permanent username:** choose a username during setup. It is stored locally and cannot be edited through the app. Usernames are normalized to lowercase and must contain 3–20 letters, numbers, or underscores.
- **Editable public profile:** display name and bio can be updated later. Tap a sender's name or username to view their profile.
- **Text messages and clickable links:** messages support up to 320 characters. Recognized URLs and common domain names can be opened in the device browser.
- **Photo messages:** choose an image from the device. Meshline compresses it to JPEG, resizes it when needed, and stores it in app-private storage. The current source sets a 2 MB attachment ceiling.
- **Sender-side deletion:** a user can delete their own message. A deletion record is relayed to peers so it can be applied when devices reconnect. The app does not show a delete action for another user's message.
- **Local message history:** messages, deletion records, and public profiles are stored on the device using Room/SQLite.
- **Store-and-forward relaying:** new messages are de-duplicated, saved locally, and forwarded to connected peers while their hop budget remains.
- **Peer catch-up:** when two devices connect, they exchange retained messages, profiles, and deletion records. Photo files are transferred separately from their message metadata.
- **Background service and notifications:** a user-started foreground service maintains nearby discovery while Android allows it to run and can show notifications for new messages.

## How offline delivery works

Meshline uses **Google Play services Nearby Connections** with the `P2P_CLUSTER` strategy. Nearby Connections abstracts the local radio transport and can use Bluetooth, Bluetooth Low Energy, and Wi-Fi technologies to discover nearby devices and exchange data. It is designed to work without an Internet connection.

A typical relay path looks like this:

1. Phone A sends a message while Phone B is nearby.
2. B stores the message and can relay it to another Meshline phone when a connection is available.
3. Phone C can receive the message from B later, even if C was not near A when A originally sent it.

Each message starts with a finite hop budget. A relay reduces that budget, preventing a message from circulating forever. Message IDs are stored locally to suppress duplicates.

**This is not a global live chat server.** A message cannot reach a distant phone unless the devices come within communication range through a working chain of Meshline peers. Delivery can be delayed or may never happen if no suitable relay path forms. The local databases on different phones are synchronized opportunistically; there is no single worldwide database.

Meshline does not require mobile data or an Internet connection for the peer-to-peer exchange itself. It does require Google Play services and the local radios needed by Nearby Connections. Keep **Bluetooth and Wi-Fi enabled** for the best chance of discovery and transfer. You do not need to pair phones manually in Android Bluetooth settings.

## Download and install

1. Open the repository's [Releases page](https://github.com/sanchar303/meshline-android/releases).
2. Download the APK attached to the release you want to test.
3. Open the APK on your Android phone. Android may ask you to allow installation from the browser or file manager that opened it.
4. Review the release notes before installing, especially the **Known issues** section.

### Important note about the v1.6.3 debug APK

The `Meshline_v1.6.3-debug_20261210.apk` build is an older debug preview. The v1.6.3 source manifest restricted `ACCESS_WIFI_STATE` to Android API 32 and below. On Android 13 (API 33) and later, this can cause Nearby discovery to fail with `MISSING_PERMISSION_ACCESS_WIFI_STATE (8032)`.

The permission restriction was corrected in the v1.6.4 source. **Do not present the v1.6.3 APK as the recommended current download for Android 13+ users.** Build and test an APK from the corrected v1.6.4 source before making that the main public download.

## First launch

1. Open Meshline and create a profile.
2. Choose a username carefully. It is permanent within that local installation and cannot be changed in the app later.
3. Set a display name. Unlike the username, the display name and bio can be edited later.
4. Grant the requested Nearby permissions. Allow notifications if you want message alerts.
5. Turn on Bluetooth and Wi-Fi, then tap **Connect** if the mesh has not started automatically.
6. Keep the Meshline foreground-service notification active while you want the device to participate in discovery and relaying.

There is no central username registry. Two people on disconnected devices can independently choose the same username. Meshline uses an internal profile ID to distinguish those local profiles. Clearing app data or uninstalling can erase the locally stored profile and message history.

## Permissions and device requirements

- **Android 8.0 (API 26) or newer.** This is the current minimum SDK in the project.
- **Google Play services.** Nearby Connections is provided through Google Play services; devices without a compatible installation may not be able to join the mesh.
- **Bluetooth and Wi-Fi.** Keep both enabled. The app does not need an Internet connection for nearby peer-to-peer message exchange.
- **Nearby Devices / Bluetooth permissions.** Newer Android versions request the relevant Bluetooth scan, advertise, and connect permissions.
- **Nearby Wi-Fi permission.** Android 13 and newer may request `NEARBY_WIFI_DEVICES` for supported nearby Wi-Fi operations.
- **Location permission on older Android versions.** Android versions before the newer Nearby permission model may require location permission for radio discovery. Meshline does not use this permission to read GPS coordinates.
- **Notification permission.** Android 13 and newer require notification permission for normal chat notifications.
- **Foreground service.** Android displays an ongoing notification while Meshline's nearby service is active. Battery-management settings on some manufacturers can still restrict background work.

The exact runtime prompts depend on the Android version and device firmware. Grant the permissions shown by the app if you want nearby discovery, photo sharing, and notifications to work.

## Build from source

### Requirements

- Android Studio with Android SDK Platform 36 and Build Tools 36.0.0
- JDK 17
- Gradle 8.14.8 (the repository includes the Gradle wrapper)
- An Android device or emulator for UI testing; nearby peer-to-peer behavior must be validated on physical phones

### Build a debug APK

On macOS or Linux:

```bash
git clone https://github.com/sanchar303/meshline-android.git
cd meshline-android
./gradlew assembleDebug
```

On Windows PowerShell:

```powershell
git clone https://github.com/sanchar303/meshline-android.git
cd meshline-android
.\gradlew.bat assembleDebug
```

The debug APK is created at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

### Main build technologies

| Area | Technology |
|---|---|
| Language | Kotlin |
| UI | Jetpack Compose, Material 3 |
| Nearby transport | Google Play services Nearby Connections |
| Local storage | Room / SQLite |
| Async work | Kotlin Coroutines |
| Annotation processing | KSP2 |
| Android build | Android Gradle Plugin, Gradle, JDK 17 |

The project uses a foreground Android service for nearby advertising/discovery and peer communication. The service source file is named `BleMeshService.kt`, while the current transport implementation uses Nearby Connections.

## GitHub Actions

The workflow at `.github/workflows/android.yml` builds a debug APK when code is pushed to `main` or `master`, on pull requests, or when manually started.

To download the build artifact:

1. Open the repository's **Actions** tab.
2. Select **Build Meshline Android APK**.
3. Open a successful workflow run.
4. Download the artifact named **Meshline-debug-apk**.
5. Extract the artifact ZIP to get `app-debug.apk`.

A debug APK is intended for testing. It is not a Play Store release package and is signed with the debug signing configuration.

## Privacy and security

Meshline is a **public-room prototype**, not a private messenger.

- Messages, usernames, display names, bios, and attached images are intended to be shared with other Meshline peers.
- Nearby Connections protects individual device-to-device connections, but Meshline does **not** implement end-to-end encryption across the relay network. A relay device may be able to read the content it receives and forwards.
- Usernames are not verified or globally reserved. The app's local rule that a user can delete only their own message is not cryptographic proof of authorship; a modified client could forge protocol data.
- The app has no central moderation service, global account authority, spam prevention, abuse reporting backend, or cloud backup.
- Do not send passwords, financial details, private photographs, or other sensitive information through the public room.

## Current limitations

- **Experimental:** no production reliability, security, or battery-life guarantees are made.
- **Range and delivery:** devices must be within local radio range and connected. Multi-hop delivery depends on other Meshline devices encountering one another and successfully relaying data.
- **Background restrictions:** Android and device manufacturers may pause or stop background activity.
- **Single public room:** the app currently has one shared room rather than private rooms or direct messages.
- **Message size:** text is limited to 320 characters.
- **Photo size:** the current source limits compressed JPEG attachments to 2 MB. Large images are resized and recompressed; some images may still be rejected.
- **Local retention:** the database keeps up to 1,200 messages, a bounded de-duplication history, and a bounded cache of public profiles/deletion records. This is not an unlimited archive.
- **Identity:** usernames are fixed locally but are not globally unique, and there is no identity export or recovery service.
- **Google Play services:** Nearby-based discovery depends on compatible Google Play services.
- **No end-to-end encryption:** assume that anything sent to the public room can be read by participating relay devices.

## Report a problem

Please open an [Issue](https://github.com/sanchar303/meshline-android/issues) and include as much of the following as possible:

- Phone manufacturer and model
- Android version and API level
- Meshline version and whether it is a debug APK
- Whether Bluetooth and Wi-Fi are enabled
- Which permissions were granted
- Number of phones used and approximate distance between them
- Exact steps to reproduce the issue
- The full error/status text shown by Meshline
- Relevant GitHub Actions build log, if the problem is a build failure

For message/photo problems, say whether peer discovery succeeded, whether a connection was established, and whether the text message or image transfer failed.

## License

This repository currently has no `LICENSE` file. Until a license is added, do not assume that the source may be redistributed, modified, or incorporated into another project. If the intention is to invite reuse and contributions, add an explicit open-source license to the repository.

---

Meshline is an independent experimental project. Nearby Connections and Google Play services are Google technologies; this project is not affiliated with or endorsed by Google.
