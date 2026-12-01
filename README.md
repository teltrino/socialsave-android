<img src="docs/images/tellawy-icon.png" width="64" height="64" alt="Tellawy Downloader app icon">

# Tellawy Downloader for Android

[![Android checks](https://github.com/teltrino/socialsave-android/actions/workflows/android.yml/badge.svg)](https://github.com/teltrino/socialsave-android/actions/workflows/android.yml) ![Android 12+](https://img.shields.io/badge/Android-12%2B-3DDC84) [![GPLv3](https://img.shields.io/badge/license-GPLv3-blue)](LICENSE)

**Save video and audio from supported links, organize downloads, and listen offline.**

Tellawy Downloader is the Android app in the SocialSave repository. Paste a link or share one from another app to save it as MP4 or MP3. Downloads, conversion, and playback run on the device, with no app account or application server required.

[Screenshots](#screenshots) · [Get started](#get-started) · [Build from source](docs/BUILDING.md) · [Architecture](docs/ARCHITECTURE.md) · [Privacy](docs/PRIVACY.md)

## Screenshots

Captured in Tellawy Downloader 1.0.0 on an Android emulator with demo media and playlists. Select a screenshot to open it at full size.

<p>
  <a href="docs/screenshots/01-download.png"><img src="docs/screenshots/01-download.png" width="210" alt="Download screen with link input, MP3 and MP4 options, and playlist setup"></a>
  <a href="docs/screenshots/02-queue.png"><img src="docs/screenshots/02-queue.png" width="210" alt="Download queue with status filters and individual entries"></a>
  <a href="docs/screenshots/03-playlists.png"><img src="docs/screenshots/03-playlists.png" width="210" alt="Playlists screen with saved collections"></a>
</p>
<p>
  <a href="docs/screenshots/04-library.png"><img src="docs/screenshots/04-library.png" width="210" alt="Offline library with search and audio and video filters"></a>
  <a href="docs/screenshots/05-now-playing.png"><img src="docs/screenshots/05-now-playing.png" width="210" alt="Now Playing screen with cover art, playback controls, and Up Next"></a>
</p>

The Download preview crops the [*Big Buck Bunny* thumbnail](https://www.youtube.com/watch?v=aqz-KE-bpKQ). © 2008 Blender Foundation / [www.bigbuckbunny.org](https://peach.blender.org/about/). [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/).

## What you can do

- **Download from a link.** Paste or share a link, check its preview, then choose an MP4 resolution or an MP3 bitrate. Video quality depends on what the source offers.
- **Manage your queue.** Check progress, filter downloads by status, cancel active work, and retry or clear failed and canceled entries.
- **Build playlists.** Create collections from local downloads or link a public or unlisted YouTube playlist for on-demand MP3 or MP4 downloads. Reorder tracks, remove them from individual playlists, and keep the original downloads in your library. New items go to the end of a linked playlist once you set a custom order.
- **Browse and play offline.** Search and filter your library, then share completed files or play audio with Shuffle, Repeat, Up Next, and Android lock-screen controls.
- **Import and resume.** Add existing audio and video through the Android file picker. Resume playback from the Library and see which videos you finished in the built-in player.
- **Manage storage and backups.** See the largest saved files, delete individual copies from the device, and export or restore playlists with an optional copy of the offline media.

## Get started

Use a phone or tablet running **Android 12 or later**. Build a debug APK with the [build guide](docs/BUILDING.md), or follow the [installation guide](docs/INSTALLATION.md) if you already have a maintainer-signed APK. For an in-place update, use an APK signed with the same key as the version on the device.

| 1.1.0 APK | Device architectures | Size |
| --- | --- | ---: |
| ARM64 | `arm64-v8a` | 57.5 MiB |
| Universal | `arm64-v8a`, `armeabi-v7a`, `x86_64` | 149.7 MiB |

1. Open **Download** and paste a link, or share it to Tellawy from another app.
2. Choose **MP4** or **MP3**, select the quality, and start the download.
3. Find completed files in **Library** and in `Downloads/Tellawy downloader`. Android MediaStore makes the files available to other apps.
4. To import a YouTube playlist, select **Set up new playlist** or open the **Playlists** tab.

## Supported sources and limits

Earlier releases were tested on an OPPO Reno4 running Android 12 with YouTube videos and Shorts, MP3 and MP4 downloads, and Instagram Reels. Results on other sites depend on yt-dlp and can change as those sites change.

YouTube playlist sync needs a public or unlisted playlist. Account-private lists such as **Liked videos** and **Watch Later** require account access. Tellawy has no account or cookie import. Download only media you have permission to save.

The queue processes one item at a time. If Android stops the app, reopen it and select **Resume queue** in the **Queue** tab. Interrupted downloads restart from the beginning, and large files need space for staging and the final copy.

## Development

Tellawy is built in Kotlin with native Android views. It uses yt-dlp for extraction, FFmpeg for conversion, SQLite for the queue and playlists, and Android MediaStore and MediaSession for files and playback controls.

With **JDK 17** and **Android SDK 35** installed, run the checks and build on Linux or macOS.

```sh
bash ./gradlew testDebugUnitTest lintDebug assembleDebug
```

On Windows, use the Gradle wrapper in PowerShell.

```powershell
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug
```

The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. GitHub Actions checks the bundled engine checksum, runs unit tests and Android lint, and builds the debug APK. See the [build guide](docs/BUILDING.md) for APK variants and signing.

## Contributing and licensing

[Contributions](CONTRIBUTING.md) and [bug reports](https://github.com/teltrino/socialsave-android/issues) are welcome. Helpful reports include the device, Android and app versions, the affected source, and redacted error details.

This project was developed iteratively with Codex as an AI development collaborator. The maintainer led product decisions, physical-device testing, feedback, and release review. Extraction and conversion are powered by [yt-dlp](https://github.com/yt-dlp/yt-dlp), [youtubedl-android](https://github.com/yausername/youtubedl-android), and [FFmpeg](https://ffmpeg.org/).

Tellawy’s source is licensed under the [GNU General Public License v3](LICENSE). Bundled components retain their own licenses. See [third-party notices](THIRD_PARTY_NOTICES.md) for provenance and source references.
