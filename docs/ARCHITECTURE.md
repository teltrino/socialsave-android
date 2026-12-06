# Architecture

SocialSave for Android (distributed as Tellawy downloader) is a native Kotlin app. Extraction and media processing run on the device, without an application backend. Media websites, YouTube oEmbed, and GitHub releases remain external services.

## Source code dependencies

Tellawy uses the Dependency Rule from [The Clean Architecture](https://blog.cleancoder.com/uncle-bob/2012/08/13/the-clean-architecture.html). The Kotlin/JVM module [`:core`](../core) has no dependency on `:app` or the Android SDK. Android code calls the use cases and implements the interfaces those use cases own.

```mermaid
flowchart LR
    UI["MainActivity and Android services"] --> UseCases["Core use cases"]
    Adapters["SQLite, MediaStore, preferences, and extractor adapters"] --> Ports["Core ports and request/result models"]
    UseCases --> Ports
    UseCases --> Rules["Core media, playlist, and playback rules"]
```

| Location | Responsibility |
| --- | --- |
| `core/media` | Download requests, quality matching, and supported social links. |
| `core/download` | Queue submission and retry. Reuses an active match with the same format and session, and preserves the job ID when filling a missing-media backup reference. |
| `core/playlist` | Reads a playlist snapshot through a source interface, decides which media to reuse or queue, and applies exclusions and custom order. |
| `core/playback` | Audio queue order, shuffle and repeat rules, and the checkpoint policy for resuming offline playback. |
| `core/spotify` | Spotify link parsing and track matching by title, artist, duration, and recording version. |
| `core/library` | Folder name validation and the steps for deleting saved media and its playback checkpoint. |
| `:app` | Views, Android lifecycles, player and file-picker integration, SQLite queries and migrations, JSON parsing, engine requests, notifications, and backup ZIP handling. |

The sync path illustrates both directions of the boundary. `DownloadService` invokes `SyncPlaylist`. The use case reads a plain playlist snapshot through `PlaylistSource` and asks `PlaylistSyncStore` to commit the result. The SQLite adapter maps its rows to core input types. Queue writes, playlist membership, and sync status commit in one transaction, so a failed sync cannot leave a partially applied playlist.

Run the core tests with `./gradlew :core:test`. They exercise the rules with in-memory implementations of the ports. The Android instrumentation suite also exercises sync and transaction rollback against SQLite alongside the library and backup flows.

## Runtime flow

![SocialSave runtime architecture: Kotlin UI and cached previews, foreground download service, embedded yt-dlp/Python/QuickJS through youtubedl-android, FFmpeg processing, private staging and MediaStore, and verified engine updates.](images/socialsave-runtime.png)

[Full-size PNG](images/socialsave-runtime.png) · [Editable SVG](images/socialsave-runtime.svg)

The diagram covers the original download pipeline. The flow below adds the persistent queue, playlist sync, and offline player. The updater downloads outside the engine lock and waits for active engine operations before installing a verified version.

<details>
<summary>Text-based flow (Mermaid)</summary>

```mermaid
flowchart TD
    Share[Android share sheet / pasted URL] --> UI[MainActivity]
    UI --> Preview[LinkPreview]
    Preview --> Cache[Local preview cache]
    Preview --> OEmbed[YouTube oEmbed]
    Preview -->|Fallback / other sites| Engine[Engine]
    UI --> Queue[QueueDownloads use case]
    Queue --> Store[SQLite download and playlist store]
    Store <--> Service[Foreground DownloadService]
    Service --> Sync[SyncPlaylist use case]
    Sync --> Store
    Sync --> Playlist[YouTube playlist extraction]
    Playlist --> Engine
    Sync --> Spotify[Spotify public metadata]
    Service --> Match[Spotify track matching]
    Match --> Spotify
    Match --> Engine
    Service --> Engine
    Engine --> YTDLP[yt-dlp + Python + QuickJS]
    YTDLP --> FFmpeg[FFmpeg]
    FFmpeg --> Staging[Private staging directory]
    Staging --> MediaStore[Android MediaStore]
    MediaStore --> Downloads[Downloads / Tellawy downloader]
    MediaStore --> Player[Offline PlaybackService]
    Store --> UI
    Update[Background engine update check] -->|Verified atomic installation| Engine
```

</details>

| Component | Responsibility |
| --- | --- |
| `MainActivity` | Download, playlists, queue and library screens, with shared links, automatic previews, and player controls. |
| `LinkPreview` | Lightweight YouTube metadata, a bounded 24-hour local cache, and extractor fallback. |
| `PlaylistExtractor` | YouTube link validation, media IDs, and conversion of yt-dlp JSON to an ordered playlist snapshot. |
| `SpotifyCatalog` / `SpotifyAudioSource` | Read public preview metadata and find a matching YouTube source before queuing or extracting audio. Spotify track IDs keep playlist membership and duplicate checks stable. |
| `Engine` | Native runtime initialization, requests, disk caching, serialized extraction/installation, and checksum-verified updates. |
| `DownloadStore` | SQLite jobs, local and linked playlists, mixed-media folders, ordered membership, shared media references, and recovery of interrupted state. |
| `DownloadService` | Sequential foreground sync and download operations, cancellation, notifications, retry, FFmpeg processing, and MediaStore publishing. |
| `PublicSocialVideo` | Direct MP4 retrieval for eligible public Facebook Reels, staged for publishing by `DownloadService`. |
| `PlaybackService` | Offline audio playback from MediaStore, with a selectable playback queue, Shuffle, Repeat, and a platform MediaSession for system controls. |
| `VideoActivity` / `PreferencesPlaybackBookmarkStore` | Local video playback and persistence for playback checkpoints. |
| `LibraryMedia` / `PlaylistArchive` | File-picker imports, storage size reporting, explicit file removal, and portable playlist backups with optional media copies. |
| `DownloadSettings` / `NetworkFailure` | Format selectors and network failure classification. |

Previewing a YouTube link does not require full format extraction. Update network requests do not hold the extraction lock; installation waits for an active extraction, then atomically replaces the verified engine file. Media is staged privately, copied to a pending MediaStore item, and made visible only on success.

Transient failures can trigger one fresh extraction using IPv4. Resolution is a maximum, and available source formats determine actual quality. Increasing MP3 bitrate cannot restore quality absent from the source.

The queue persists across process exits. The user can resume it from the app when Android stops foreground work. Playlist sync matches saved media by source and format and keeps local files when an entry disappears from the source.

Local playlists reference completed downloads. Membership and order edits apply to the playlist without making copies of the files. A linked playlist uses source order until the user saves a custom order. Later syncs update membership and append newly discovered items.

Imports use MediaStore copies. Backups store playlist sources and ordered playlist and folder membership in a versioned ZIP. Restore merges collections and records missing-media references when restoring a metadata-only backup.

The historical package ID `com.sahab.downloader` is retained so existing installations can receive signed updates.
