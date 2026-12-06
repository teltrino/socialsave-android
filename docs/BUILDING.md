# Building from source

## Requirements

- JDK 17.
- Android SDK platform 35 and build tools 35.0.0 (install with Android Studio's SDK Manager).
- Internet access for the first dependency download. Gradle 8.11.1 is downloaded by the checked-in wrapper and verified against its pinned distribution checksum.

Set `JAVA_HOME` and `ANDROID_HOME` to your installations, or open this project in Android Studio and let it select the SDK. Keep machine-specific SDK paths in ignored `local.properties`.

## Debug build

Windows PowerShell:

```powershell
.\gradlew.bat :core:test testDebugUnitTest lintDebug assembleDebug
```

Linux / macOS:

```sh
bash ./gradlew :core:test testDebugUnitTest lintDebug assembleDebug
```

The APK is `app/build/outputs/apk/debug/app-debug.apk`. It is signed with a development key and is suitable for local testing. It cannot replace the maintainer-signed release APK; use an emulator or a separate test device, or uninstall the release first if you accept losing its local app data.

The optional Windows helper `./build.ps1` defaults to a debug build and copies the result to `dist/`. It can also reuse ignored runtimes under `.tools/` if present; those runtimes are not needed in a fresh clone when JDK/SDK are configured normally.

## Signed release build

Create your own release keystore with JDK `keytool` or Android Studio. Copy `signing.properties.example` to a private location and fill in its four properties. Use forward slashes in paths, including on Windows. The example contains placeholders only.

```powershell
.\build.ps1 -Configuration Release -SigningProperties C:/private/tellawy-signing.properties
.\build.ps1 -Configuration Release -SigningProperties C:/private/tellawy-signing.properties -Abi arm64-v8a
```

The helper produces the universal APK by default. Pass `-Abi` with a supported ABI for a smaller APK. The helper writes a SHA-256 file alongside each APK. To select an ABI directly through Gradle, pass `-PtargetAbi=arm64-v8a` to the command below.

```sh
bash ./gradlew assembleRelease -PsigningProperties=/private/tellawy-signing.properties
```

Without signing properties, Gradle can create an unsigned release APK; it is not an installable release. The PowerShell release helper fails early if signing is missing. Independently signed builds cannot update the maintainer's APK. For compatible updates, preserve the package ID and signing key and increase `versionCode`.

Never upload keystores, passwords, `.tools/`, `local.properties`, or `.env` files. APKs belong in release assets, rather than Git history. Keep an offline backup of your own signing materials.

## Engine and dependency provenance

The official yt-dlp engine is bundled as `app/src/main/res/raw/ytdlp`, which overrides the Android wrapper's default engine resource. The digest and version are recorded in `app/src/main/assets/engine/version.json`. Update and verify this manifest when replacing the engine. The wrapper brings Python, QuickJS, and FFmpeg native libraries for the configured ABIs.

See [third-party notices](../THIRD_PARTY_NOTICES.md) for the dependency/source map. If redistributing native binaries, preserve their notices and provide corresponding source as required by their licenses.

## Checks

GitHub Actions runs the same unit tests, lint, and debug build on Ubuntu with JDK 17. It needs no release key. Physical-device checks remain necessary for native execution, conversion, storage, notifications, and manufacturer background restrictions.

On a fresh, disposable Android emulator, install the debug and Android test APKs and run the playback and browser-session smoke check. It uses a bundled test video and synthetic cookies.

```sh
bash ./gradlew assembleDebug assembleDebugAndroidTest
adb install -t app/build/outputs/apk/debug/app-debug.apk
adb install -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -r -e verifyPlaybackAndSessions 1 com.sahab.downloader.test/com.sahab.downloader.DocumentationScreens
```

## README screenshots

Run the [Android screenshot workflow](https://github.com/teltrino/socialsave-android/actions/workflows/android-screenshots.yml) to refresh the gallery. It installs a debug build on a fresh Android 12 emulator, opens the actual screens with demo media, and uploads seven PNGs as `tellawy-screenshots`.
