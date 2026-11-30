# TeleDrive for iOS

The iOS app reuses the shared Kotlin code (`:shared`) and the Compose UI (`:ui`). The `iosApp`
folder holds only the parts that must be native: the Swift entry point, the TDLib bridge and the
share extension.

## How it fits together

| Piece | Where |
| --- | --- |
| Compose UI, view models, repositories, transfer engine | `ui/src/commonMain`, `shared/src/commonMain` (same code as Android and desktop) |
| Telegram client | `TdJsonTelegramClient` (`shared/src/commonMain/.../core/telegram/tdjson`). It talks to TDLib's JSON interface |
| TDLib itself | [TDLibFramework](https://github.com/Swiftgram/TDLibFramework) (Swift Package), pinned to TDLib 1.8.66, which is the version the desktop app uses |
| Bridge | `iosApp/TdJsonBridge.swift` implements the Kotlin `TdJsonTransport` interface over `td_json_client` |
| Platform services | `ui/src/iosMain/.../ios`: Keychain credential key, file pickers, share sheet, Face ID gate, AVPlayer streaming, PDFKit, Photos backup, BGTaskScheduler |

The Kotlin side has no C interop, so the shared code compiles for iOS on any host.
`./gradlew :ui:compileKotlinIosArm64` works on Linux. Linking and running need a Mac.

## Build on a Mac

Requirements:

- Xcode 16 or newer
- JDK 17 (`brew install --cask temurin@17`)
- XcodeGen (`brew install xcodegen`)

Steps:

1. Fill in `iosApp/Configuration/Config.xcconfig`:
   - `TEAM_ID`: your Apple team.
   - `BUNDLE_ID`: an ID you own.
   - `APP_GROUP_ID`: an app group of the form `group.<something>`.
2. Generate the project:
   ```sh
   cd iosApp
   xcodegen
   open TeleDrive.xcodeproj
   ```
3. In Signing & Capabilities, let Xcode register the app group for both the TeleDrive and
   ShareExtension targets.
4. Build and run. The "Compile Kotlin" build phase runs
   `./gradlew :ui:embedAndSignAppleFrameworkForXcode`. The first build downloads Gradle
   dependencies and the TDLib xcframework, so it takes a while.

On first launch, enter your Telegram `api_id` and `api_hash` from https://my.telegram.org, the same
as on the other platforms.

## Tests to run on the Mac

These compile on Linux but only run on macOS:

```sh
./gradlew :shared:iosSimulatorArm64Test   # crypto known-answer tests against CryptoKit
```

The JSON Telegram client is covered on the JVM with a fake TDLib:
`./gradlew :shared:desktopTest --tests '*TdJsonTelegramClientTest*'`.

## Platform behaviour

- **Storage.** App data lives in Application Support and is excluded from iCloud backup. Downloads
  go to `Documents/TeleDrive`, which the Files app shows under *On My iPhone › TeleDrive*. The
  download location cannot be changed.
- **Credentials.** A random 256-bit key is kept in the Keychain
  (`AfterFirstUnlockThisDeviceOnly`), so background tasks can read it. It seals the stored API
  credentials with AES-GCM.
- **Uploads.** Uploads can come from:
  - the photo library (PHPicker);
  - Files (document picker, copied into the app);
  - the share sheet, through the share extension. It saves items to the app group inbox, and the
    app picks them up when it next comes to the foreground;
  - "Open in TeleDrive".
- **Media.** Playback uses AVPlayer:
  - Formats AVPlayer supports (MP4, MOV, M4A, MP3, ...) play inline and stream straight from
    Telegram through an `AVAssetResourceLoader`, with no local server.
  - Other formats open in the share sheet once downloaded.
  - PDFs render with PDFKit.
- **App lock.** App lock uses Face ID or Touch ID, falling back to the device passcode.
- **Photo backup.** iOS has no camera folder to scan, so the backup flow works like this:
  1. New library items are copied into a private `Camera` folder, which is offered as the backup
     folder.
  2. The existing backup pipeline uploads them.
  3. Each copy is deleted once Telegram holds it. A ledger of exported asset IDs keeps a photo from
     being exported twice.
- **Background work.** iOS decides when background tasks run, so backups are best-effort. The work
  runs at these points:
  - When the app comes to the foreground.
  - In the background, iOS gives a grace period of about 30 seconds so an upload in progress can
    finish.
  - A `BGAppRefreshTask` runs short sweeps.
  - A `BGProcessingTask` runs full backups. iOS usually runs it overnight while the device is
    charging.
- **Not available on iOS:**
  - In-app APK updates.
  - Choosing a download folder.
  - Screen-capture blocking.
  - Dynamic color.
