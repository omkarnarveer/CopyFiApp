# CopyFi for Android

Fast, private, local-network file sharing for Android — built with **Jetpack Compose**, **Material 3**, and end-to-end **AES-256-GCM** encryption.

Share files, photos, folders, and text between Android phones, CopyFi Desktop, or any device with a web browser on the same Wi-Fi or hotspot — no cloud, no account, and no extra Bluetooth permissions required.

## Download & Install

- **Latest Release (`v1.0.0`)**: [GitHub Releases](https://github.com/omkarnarveer/CopyFiApp/releases/tag/v1.0.0)
- **Signed APK**: [CopyFi-v1.0.0.apk](https://github.com/omkarnarveer/CopyFiApp/releases/download/v1.0.0/CopyFi-v1.0.0.apk) (`23.0 MB`, Android 8.0+ / API 26+)
- **APK SHA-256**: `e258be88db1685d63e47f85a0c8b7741514bdec920a07468cddd64808955ee8c`
- **Signing Certificate SHA-256** (APK Signature Scheme v2 & v3, RSA 2048-bit): `9105c0d6945f7c8fa6590fc3fd937a9109f89595017645110b2cbcc13df334f6`

## Features

- **Automatic Local Discovery**: Finds nearby CopyFi devices over UDP multicast/broadcast and Android NSD (`_copyfi._tcp.`), with manual IP and QR-code fallback.
- **Clean 3-Tab Experience**:
  - **Send**: Pick files, photos, folders, or text snippets and send directly to any paired or nearby device.
  - **Receive**: Ready-to-receive screen with a scannable QR code (**Web Drop**) so browsers can send and download without installing the app.
  - **History**: Live transfer progress (speed, ETA, pause/resume, cancel) and completed transfer history.
- **End-to-End Security**:
  - RFC 3526 Group 14 **DH-2048** key exchange + **HKDF-SHA256** + 6-digit **SAS verification code**.
  - **HMAC-SHA256** request authentication and **AES-256-GCM** encrypted resumable 1 MiB transfer blocks.
  - Optional PIN protection and one-tap browser approval for Web Drop.
  - `android:allowBackup="false"` and backup exclusions keep device identity, PINs, and paired session keys off cloud backups.
- **Resumable & Verified Transfers**: Byte-offset resume across interruptions and optional **SHA-256** integrity verification.
- **On-Demand Remote PC Files**: Browse, preview, upload to, and download from shared folders exposed by a paired CopyFi Desktop peer (plus built-in **WebDAV** endpoint for local mounts).
- **Android Share Sheet Integration**: Send files or links straight to CopyFi via `ACTION_SEND` / `ACTION_SEND_MULTIPLE`.
- **Foreground Background Service**: Keeps transfers and receiving active while minimized, with Android 15–17 `dataSync` `onTimeout` handling.

## Tech Stack

- **Language**: Kotlin 2.2
- **UI**: Jetpack Compose, Material 3, edge-to-edge system bars, Light/Dark/System themes
- **Networking**: Multi-threaded HTTP/1.1 + SSE + WebDAV server (`LanShareServer`), OkHttp client, UDP multicast + NSD (`MdnsHelper`)
- **Security**: `SecurityCrypto` (DH-2048, HKDF-SHA256, HMAC-SHA256, AES-256-GCM)
- **Camera / QR**: CameraX + ML Kit Barcode Scanning (scanner) & pure Kotlin QR encoder (host)
- **SDK Targets**: `minSdk 26` · `compileSdk 37` · `targetSdk 37`

## Project Structure

```text
app/src/main/java/com/example/copyfi/
├── CopyFiApp.kt                 # Application entry point
├── CopyFiConstants.kt           # Protocol ports, buffer & transfer constants
├── MainActivity.kt              # Navigation shell, pickers, share-intent handling
├── crypto/SecurityCrypto.kt     # DH-2048, HKDF-SHA256, SAS, HMAC, AES-256-GCM
├── engine/CopyFiEngine.kt       # Core transfer, pairing, QR & Web Drop coordinator
├── model/Models.kt              # Wire & persistence data models
├── network/                     # DiscoveryService, MdnsHelper, TransferProtocolClient
├── server/                      # LanShareServer, WebDavHandler, ZipStoredStream
├── service/                     # CopyFiForegroundService (API 35+ onTimeout compliant)
├── storage/StorageHelper.kt     # Safe SAF / DocumentFile & local storage helpers
├── store/Stores.kt              # Atomic JSON persistence for config, sessions, jobs
├── ui/                          # Compose screens, components, modals, ViewModel & theme
└── util/                        # PathUtils, QrCodeEncoder, ClipboardHelper
```

## Getting Started

### Prerequisites
- Android Studio (latest stable) with Android SDK API 37
- JDK 11+ (Gradle toolchain configured via `gradle/gradle-daemon-jvm.properties`)

### Build & Run Tests

```powershell
# Run JVM unit & LAN protocol integration tests
.\gradlew.bat :app:testDebugUnitTest

# Run Android lint on release variant
.\gradlew.bat :app:lintRelease

# Build debug APK
.\gradlew.bat :app:assembleDebug

# Build release APK & AAB (R8 minified + resource shrunk)
.\gradlew.bat :app:assembleRelease :app:bundleRelease
```

### Signed Release Build

1. Generate your own private keystore (keep it backed up outside the repository):
   ```powershell
   keytool -genkeypair -v -keystore copyfi-release.jks -storetype PKCS12 -alias copyfi -keyalg RSA -keysize 2048 -validity 10000
   ```
2. Copy [`keystore.properties.example`](keystore.properties.example) to `keystore.properties` (gitignored) and fill in your credentials — or set the environment variables `COPYFI_KEYSTORE_PATH`, `COPYFI_KEYSTORE_PASSWORD`, `COPYFI_KEY_ALIAS`, and `COPYFI_KEY_PASSWORD`.
3. Run:
   ```powershell
   .\gradlew.bat :app:assembleRelease :app:bundleRelease
   ```
   Outputs are written to `app/build/outputs/apk/release/app-release.apk` and `app/build/outputs/bundle/release/app-release.aab`.

> **Before Google Play submission**: Update `applicationId` in `app/build.gradle.kts` from `com.example.copyfi` to your own unique package name.

## Security

See [`SECURITY.md`](SECURITY.md) for the local-network threat model and vulnerability reporting instructions. Never commit `*.jks`, `*.keystore`, or `keystore.properties`.

## Contributing

Contributions are welcome — see [`CONTRIBUTING.md`](CONTRIBUTING.md) for guidelines and test checks.

## License

Released under the [MIT License](LICENSE).
