# Changelog

## 1.6.0

- Add a Spotify Download tab for public Spotify tracks and playlists. Tellawy looks for matching YouTube audio and queues MP3s through the existing download engine.
- Save Spotify playlists under Playlists for future updates. Sync uses the items visible in Spotify's public preview and keeps local ordering and exclusions.
- Check the title, artist, duration, and version before automatically selecting a YouTube source.

## 1.5.2

- Move download queue, linked playlist sync, library deletion, and playback rules into a standalone Kotlin module.
- Keep queue changes and playlist membership updates in a single SQLite transaction during sync.
- Add regression coverage for download reuse, playlist order, transactional rollback, device-file deletion, and audio repeat.

## 1.5.1

- Hide Android's status bar when opening a video and use a compact, two-row video controller.
- Clear a submitted link after the queue accepts it and open the app with the keyboard hidden.
- Skip forward or back five seconds in the audio player.

## 1.5.0

- Redesigned the video controls with direct shortcuts for audio and subtitles, rotation, sizing, and playback options.
- Double-tap the left or right half to seek by ten seconds. Swipe vertically on the left to adjust player brightness or on the right to adjust Android media volume.
- Added more sizing modes, a controls lock, configurable gestures, and a jump-to-time dialog.

## 1.4.0

- Restored Tellawy's video overlay on Android's VideoView with 10-second skips, fullscreen, Fit and Fill, playback speed, video queues, and subtitles.
- Added optional, per-site browser session import for Facebook, Instagram, TikTok, and X. Each session download is selected explicitly.

## 1.3.2

- Use Android's VideoView for in-app playback, with saved positions, folder and playlist navigation, and an external player option for playback errors.
- Show a specific error for age-restricted social videos that require an eligible signed-in account.

## 1.3.1

- Added X (Twitter) to Social and a public embed fallback for eligible video posts.
- Normalize direct Instagram and TikTok post links into their public post URLs for extraction.
- Handle video player initialization and decoder failures inside the app. Open a file with another player from the Library menu.

## 1.3.0

- Added mixed-media folders in Library, with folder membership included in backups.
- Added long-press selection, Select all, and actions for adding, removing, sharing, and deleting multiple files.
- Expanded video playback with fullscreen, rotation, Fit and Fill, 10-second skips, speed, video queues, and supported audio and subtitle tracks. Added speed to the audio player.
- Added a direct, on-device MP4 path for eligible public Facebook Reels, with yt-dlp fallback when the direct source is unavailable.

## 1.2.1

- Explain social video errors that report sign-in requirements, limited audiences, or unavailable posts. Open the original post directly from the error dialog.
- Skip automatic network retries for explicit social video access errors.

## 1.2.0

- Added a Social tab for public reels and videos. Paste or share a link to save the best available MP4 without selecting a resolution.
- Route shared Facebook, Instagram, and TikTok links to Social. YouTube videos, Shorts, and playlists keep their existing download and playlist controls.
- Retry older failed or canceled social video downloads using Best available quality.

## 1.1.0

- Import audio and video through the Android file picker and organize the imported copies in playlists.
- Resume audio and video playback, play videos inside Tellawy, and see which videos you finished.
- Check how much space audio and video use, find the largest files, and delete individual files from the device.
- Back up and restore playlist names, links, and track order, with an option to include the offline library.

## 1.0.0

- Refined the light interface and rebuilt the launcher icon as a high-contrast drawing.
- Added searchable offline media, custom playlists, direct drag reordering, and removal from linked playlists.
- Added contextual queue actions and a full audio player with Shuffle, Repeat, and Up Next.
- Added a shortcut for setting up a YouTube playlist from the Download screen.

## 0.6.2

- Unified the app and player palettes, with a light, high-contrast launcher icon.
- Added persistent removal from linked playlists and direct drag handles for reordering.

## 0.6.1

- Restored the dark palette and simplified the Tellawy launcher mark.
- Added a direct YouTube playlist setup action below Download.

## 0.6.0

- Redesigned the download, queue, playlists, library, and audio player screens with a new Tellawy identity and adaptive launcher icon.
- Added contextual actions to media and queue rows, including Retry and Remove for failed or canceled downloads.
- Added queue status filters and bulk clearing of finished queue entries.
- Added search in the offline library.

## 0.5.0

- Create offline audio or video playlists from downloads already on the device.
- Reorder playlists and preserve that order when syncing new items from YouTube.
- Add Shuffle, Repeat, and a selectable Up Next list to the audio player.
- Keep the current audio track and position when editing its playing playlist.

## 0.4.0

- Redesigned the app around Download, Playlists, Queue, and Library.
- Added on-demand YouTube playlist sync for offline audio and MP4 batch downloads.
- Added a durable download queue with cancellation, retry, progress, and media references.
- Added offline audio playback with Android media controls.
- Added optional per-architecture APKs and removed the duplicate bundled yt-dlp resource.

## 0.3.0

- Lightweight YouTube previews with a bounded 24-hour metadata cache.
- Non-blocking, automatic engine update checks and verified atomic installation.
- Persistent player-data cache, bounded retry/backoff, and IPv4 recovery.
- MP4 HTTPS/H.264/AAC preference and explicit remuxing.
- Clear diagnostics for DNS failures.

## 0.2.0

- English interface and Tellawy downloader branding.
- Automatic link inspection and separate MP3 bitrate controls.
- Updated bundled yt-dlp engine and improved error reporting.

## 0.1.0

- Initial Android 12+ prototype: text sharing, MP4/MP3 downloads, foreground notifications, and MediaStore saving.

## Public repository preparation

- SocialSave for Android repository branding; the installed app remains Tellawy downloader.
- Cross-platform Gradle launchers and pinned distribution checksum.
- Portable build/signing instructions, architecture/privacy documentation, contribution guide, and CI.
- Removed machine-specific release assumptions from the public build helper. Signing materials remain local.
