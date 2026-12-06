<img src="docs/images/tellawy-icon.png" width="64" height="64" alt="Tellawy Downloader app icon">

# Tellawy Downloader for Android

[![Android checks](https://github.com/teltrino/socialsave-android/actions/workflows/android.yml/badge.svg)](https://github.com/teltrino/socialsave-android/actions/workflows/android.yml) ![Android 12+](https://img.shields.io/badge/Android-12%2B-3DDC84) [![GPLv3](https://img.shields.io/badge/license-GPLv3-blue)](LICENSE)

**Save video and audio from supported links, organize downloads, and listen offline.**

Tellawy Downloader is the Android app in the SocialSave repository. Paste a link or share one from another app to save it as MP4 or MP3. Downloads, conversion, and playback run on the device, with no app account or application server required.

[Download APK](https://github.com/teltrino/socialsave-android/releases/latest) · [Screenshots](#screenshots) · [Build from source](docs/BUILDING.md) · [Architecture](docs/ARCHITECTURE.md) · [Privacy](docs/PRIVACY.md)

## Screenshots

Seven screens captured from Tellawy Downloader 1.5.1 on Android 12 with demo media and playlists. Select a screenshot to open it at full size.

<p>
  <a href="docs/screenshots/01-download.png"><img src="docs/screenshots/01-download.png" width="210" alt="Download screen with link input, MP3 and MP4 options, and playlist setup"></a>
  <a href="docs/screenshots/02-queue.png"><img src="docs/screenshots/02-queue.png" width="210" alt="Download queue with status filters and individual entries"></a>
  <a href="docs/screenshots/03-playlists.png"><img src="docs/screenshots/03-playlists.png" width="210" alt="Playlists screen with saved collections"></a>
</p>
<p>
  <a href="docs/screenshots/04-library.png"><img src="docs/screenshots/04-library.png" width="210" alt="Offline library with search and audio and video filters"></a>
  <a href="docs/screenshots/05-now-playing.png"><img src="docs/screenshots/05-now-playing.png" width="210" alt="Now Playing screen with cover art, playback controls, and Up Next"></a>
  <a href="docs/screenshots/06-social.png"><img src="docs/screenshots/06-social.png" width="210" alt="Social download screen with browser session settings"></a>
</p>
<p>
  <a href="docs/screenshots/07-video-player.png"><img src="docs/screenshots/07-video-player.png" width="210" alt="In-app video player with a compact controller, rotation, subtitle, and aspect controls"></a>
</p>

The Download preview crops the [*Big Buck Bunny* thumbnail](https://www.youtube.com/watch?v=aqz-KE-bpKQ). © 2008 Blender Foundation / [www.bigbuckbunny.org](https://peach.blender.org/about/). [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/).

## What you can do

**1.6.0** adds Spotify Download for public track and playlist links. Download, playlist sync, library, and playback rules are organized in a standalone Kotlin module. See the [architecture guide](docs/ARCHITECTURE.md) for the dependency boundaries and tests.

The video player opens with the Android status bar hidden and uses a compact two-row controller. The audio player has five-second skip buttons. The keyboard stays closed on launch, and the download field clears when a link is saved to the queue.

- **Download YouTube audio or video.** Paste or share a link, check its preview, and choose an MP4 resolution or MP3 bitrate.
- **Save social videos.** Open **Social** for Facebook, Instagram, TikTok, and X (Twitter). Tellawy selects the best available MP4. Optional browser sessions use an encrypted, platform-specific cookie import for content your account can access.
- **Bring over Spotify tracks and playlists.** Open **Spotify** and paste a public track or playlist link. Tellawy queues matching YouTube audio as MP3 and uses the tracks visible in Spotify's public playlist preview.
- **Manage your queue.** Check progress, filter downloads by status, cancel active work, and retry or clear failed and canceled entries.
- **Build playlists.** Create collections from local downloads or link a public or unlisted YouTube playlist for on-demand MP3 or MP4 downloads. Reorder tracks, remove them from individual playlists, and keep the original downloads in your library. New items go to the end of a linked playlist once you set a custom order.
- **Browse and play offline.** Search and filter your library, then share completed files or play audio with Shuffle, Repeat, Up Next, and Android lock-screen controls.
- **Watch and organize.** Play local videos with fullscreen, aspect controls, speed, subtitles, and saved positions. Double-tap either side to skip ten seconds. Swipe on the left for player brightness or on the right for media volume. Organize files into folders and select multiple items with a long press.
- **Import and resume.** Add existing audio and video through the Android file picker. Resume playback from the Library and see which videos you finished in the built-in player.
- **Manage storage and backups.** See the largest saved files, delete individual copies from the device, and export or restore playlists with an optional copy of the offline media.

## Get started

Use a phone or tablet running **Android 12 or later**. Download the maintainer-signed APK from [GitHub Releases](https://github.com/teltrino/socialsave-android/releases/latest) and follow the [installation guide](docs/INSTALLATION.md). For an in-place update, use an APK signed with the same key as the version on the device.

| APK variant | Device architectures | Size |
| --- | --- | ---: |
| [ARM64](https://github.com/teltrino/socialsave-android/releases/download/v1.6.0/Tellawy-downloader-1.6.0-arm64-v8a.apk) | `arm64-v8a` | 57.7 MiB |
| [Universal](https://github.com/teltrino/socialsave-android/releases/download/v1.6.0/Tellawy-downloader-1.6.0.apk) | `arm64-v8a`, `armeabi-v7a`, `x86_64` | 149.9 MiB |

1. Open **YouTube** for a YouTube link and choose MP4 or MP3 and the quality.
2. Open **Social** for a reel or social video link and tap **Download MP4**. Shared links from Facebook, Instagram, TikTok, and X open this tab automatically.
3. Open **Spotify** for a public Spotify track or playlist. Tellawy looks for matching YouTube audio and saves it as MP3.
4. Find completed files in **Library** and in `Downloads/Tellawy downloader`. Android MediaStore makes the files available to other apps.
5. To import a YouTube playlist, select **Set up new playlist** or open the **Playlists** tab.

## Supported sources and limits

Earlier releases were tested on an OPPO Reno4 running Android 12 with YouTube videos and Shorts, MP3 and MP4 downloads, and Instagram Reels. Results on other sites depend on yt-dlp and can change as those sites change.

Eligible public Facebook Reels can be saved from a direct MP4 served by Facebook. Tellawy uses yt-dlp for other sources and can try X's public embed endpoint if standard X extraction fails. Availability depends on what each platform exposes to guests.

YouTube playlist sync needs a public or unlisted playlist. Account-private lists such as **Liked videos** and **Watch Later** require account access. Download only media you have permission to save.

**Social → Browser cookies** imports a Netscape cookie file for a selected platform. Choose a session download to use it for a specific link. Provider account restrictions and session expiry still apply.

The queue processes one item at a time. If Android stops the app, reopen it and select **Resume queue** in the **Queue** tab. Interrupted downloads restart from the beginning, and large files need space for staging and the final copy.

## Development

Tellawy is built in Kotlin with native Android views. It uses yt-dlp for extraction, FFmpeg for conversion, SQLite for the queue and playlists, and Android MediaStore and MediaSession for files and playback controls.

With **JDK 17** and **Android SDK 35** installed, run the checks and build on Linux or macOS.

```sh
bash ./gradlew :core:test testDebugUnitTest lintDebug assembleDebug
```

On Windows, use the Gradle wrapper in PowerShell.

```powershell
.\gradlew.bat :core:test testDebugUnitTest lintDebug assembleDebug
```

The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. GitHub Actions checks the bundled engine checksum, runs unit tests and Android lint, and builds the debug APK. See the [build guide](docs/BUILDING.md) for APK variants and signing.

## Contributing and licensing

[Contributions](CONTRIBUTING.md) and [bug reports](https://github.com/teltrino/socialsave-android/issues) are welcome. Helpful reports include the device, Android and app versions, the affected source, and redacted error details.

This project was developed iteratively with Codex as an AI development collaborator. The maintainer led product decisions, physical-device testing, feedback, and release review. Extraction and conversion are powered by [yt-dlp](https://github.com/yt-dlp/yt-dlp), [youtubedl-android](https://github.com/yausername/youtubedl-android), and [FFmpeg](https://ffmpeg.org/).

Tellawy’s source is licensed under the [GNU General Public License v3](LICENSE). Bundled components retain their own licenses. See [third-party notices](THIRD_PARTY_NOTICES.md) for provenance and source references.
