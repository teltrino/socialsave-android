# Tellawy downloader 1.1.0

1. Transfer the signed APK to your Android 12+ phone and install it over the existing version. Use the ARM64 APK on compatible phones and the universal APK for the available ABIs.
2. Paste a link into **Download** or share one from another app. YouTube previews show the title and creator when available.
3. Choose the MP4 resolution or MP3 bitrate, then tap **Download MP4** or **Download MP3**.
4. Tap **Set up new playlist** on the Download screen to add a public or unlisted YouTube playlist. Choose MP3 for an offline audio playlist or MP4 for a video batch. Return to the playlist and tap **Update offline** or **Download videos** to fetch new items. YouTube keeps the built-in **Liked videos** list private.
5. Follow downloads in **Queue**. Long-press a failed or canceled item or open its overflow menu to **Retry download** or **Remove from queue**. Completed files appear in **Library** and in **Downloads / Tellawy downloader**.
6. Play downloaded audio from **Library** or from the saved playlist. Android media controls let you manage playback with the screen locked.
7. Choose **Playlists → Add playlist → Create from library**, select audio or video, and add files from the library. Open **Edit order**, drag a handle or enter a position, then choose **Save order**. Use a track’s menu to remove it from a playlist while keeping the file in the library.
8. Open the audio player to use **Shuffle**, choose a repeat mode, or pick a track from **Up Next**.

## Library and backups

- Open **Library → Import files** and select audio or video. Tellawy stores a copy in `Downloads/Tellawy downloader/Imported`. Those copies can be added to playlists.
- Open **Continue playback** in the Library to resume the latest unfinished item. Videos play inside Tellawy and show **Watched** once you finish them.
- Open the Library’s menu and choose **Manage storage** to see audio and video totals and browse files by size. **Delete from device** removes the saved file and its playlist entries. For imported media, this applies to the copy Tellawy created.
- Open the Playlists menu and choose **Back up playlists**. **Playlists only** saves names, links, and member order. **Playlists and media files** includes a copy of available library files. Choose **Restore backup** on the destination device. Playlist items whose files are missing stay visible so you can import the original or download it again where an original link is available.

The app checks for official engine updates in the background when opened. A verified update waits for active extraction to finish before installation. The installed engine remains available if GitHub is unreachable.

The engine is the part that understands source websites and finds downloadable media. Updating it keeps support working as sites change. About shows the installed engine version and the last update-check status.

Make the accompanying source archive available when sharing the APK. Never share .tools or signing keys.
