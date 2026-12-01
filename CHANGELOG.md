# Changelog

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
