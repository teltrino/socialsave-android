# Tellawy downloader 1.6.0

1. Transfer the signed APK to your Android 12+ phone and install it over the existing version. Use the ARM64 APK on compatible phones and the universal APK for the available ABIs.
2. Paste a YouTube link into **YouTube** or share one from another app. Previews show the title and creator when available.
3. Choose the MP4 resolution or MP3 bitrate, then tap **Download MP4** or **Download MP3**.
4. For a public reel or social video, paste its link in **Social** and tap **Download MP4**. Downloads use Best available quality. Shared Facebook, Instagram, TikTok, and X links open this tab. Retrying an older failed social video also uses Best available.
5. Tap **Set up new playlist** in **YouTube** to add a public or unlisted playlist. Choose MP3 for an offline audio playlist or MP4 for a video batch. Return to it and tap **Update offline** or **Download videos** to fetch new items. YouTube keeps the built-in **Liked videos** list private.
6. Follow downloads in **Queue**. Long-press a failed or canceled item or open its overflow menu to **Retry download** or **Remove from queue**. Completed files appear in **Library** and in **Downloads / Tellawy downloader**.
7. Play downloaded audio from **Library** or from the saved playlist. Android media controls let you manage playback with the screen locked.
8. Choose **Playlists → Add playlist → Create from library**, select audio or video, and add files from the library. Open **Edit order**, drag a handle or enter a position, then choose **Save order**. Use a track’s menu to remove it from a playlist while keeping the file in the library.
9. Open the audio player to use **Shuffle**, choose a repeat mode, or pick a track from **Up Next**.

## Spotify Download

- Open **Spotify** and paste a public Spotify track or playlist link. A track enters the MP3 queue. A playlist is saved under **Playlists**, where **Update offline** checks for newly available tracks.
- Tellawy compares the title, artist, and duration against YouTube results. The MP3 comes from the matching YouTube source. Playlist updates use the tracks visible in Spotify's public preview, and an uncertain match is reported in Queue.

## Library and backups

- Open **Library → Import files** and select audio or video. Tellawy stores a copy in `Downloads/Tellawy downloader/Imported`. Those copies can be added to playlists.
- Open **Continue playback** in the Library to resume the latest unfinished item. Videos play inside Tellawy and show **Watched** once you finish them.
- Open the Library’s menu and choose **Manage storage** to see audio and video totals and browse files by size. **Delete from device** removes the saved file and its playlist entries. For imported media, this applies to the copy Tellawy created.
- Open the Library or Playlists menu and choose **Back up library**. **Playlists and folders only** saves names, links, and membership order. **Include media files** includes a copy of available library files. Choose **Restore backup** on the destination device. Playlist items whose files are missing stay visible until the original is imported or downloaded again.

## Folders and selection

- Open **Library → Folders → Create folder** to group audio and video. **Add files** picks from the library. A saved file can appear in several folders while occupying space once.
- Press and hold a saved file to select it. Tap other files or use **Select all** for the current list. Open the selection menu to add files to a folder, share them, or delete them from the device. From within a folder, **Remove from folder** removes the selected memberships.

## Video player

- Tap the video once to show or hide the compact controls. The Android status bar hides when a video opens. Double-tap the left or right half to skip ten seconds backward or forward. Swipe up or down on the left for player brightness and on the right for Android media volume.
- The lower controls provide subtitle and audio tracks, rotation, play and pause, sizing, and more options. Choose **Fit**, **Crop to fill**, **Stretch to screen**, **16:9**, **4:3**, **19:6**, or **Original size**. The fullscreen button is in the top bar.
- The **Audio and subtitles** button can open a UTF-8 `.srt` file or select supported embedded timed-text and audio tracks. In **Video options**, change the playback speed, enter a position with **Jump to time**, lock the controls, or customize the gestures.
- Open a video from a folder or playlist to switch tracks or open **Video queue**. On narrow screens, **Video options** also contains the skip and track-switch buttons.
- Choose **Open with** from the Library file menu or the playback error dialog to use another installed player.

## Social videos that will not download

In **Queue**, open the failed item's menu and select **View error details → Open original**. If a video plays without signing in, try copying its link from the original post into **Social**. Videos limited to a specific audience need a link or file the owner can share. Use **Copy details** to report a public video that still fails, and review the copied text for private links before sharing it.

## Optional browser sessions

1. Export a Netscape `cookies.txt` file from your own signed-in browser profile. A profile dedicated to the chosen platform keeps the export limited to that session. Follow the [yt-dlp cookie file guide](https://github.com/yt-dlp/yt-dlp/wiki/FAQ#how-do-i-pass-cookies-to-yt-dlp).
2. Transfer the file directly to the device. Go to **Social → Browser cookies**, select the platform, and choose **Import file**. Tellawy filters to that platform and encrypts the saved session on the device.
3. Paste a supported link and tap **Download with … session**. For a failed item, use its **Retry with … session** action. The regular **Download MP4** and **Retry download** actions use guest access.
4. Delete the transfer copy of `cookies.txt` when finished. Use **Remove session** to clear the saved session and **Queue** to cancel any download already using it. If the site expires the session, import a fresh file and retry with it.

The app checks for official engine updates in the background when opened. A verified update waits for active extraction to finish before installation. The installed engine remains available if GitHub is unreachable.

The engine is the part that understands source websites and finds downloadable media. Updating it keeps support working as sites change. About shows the installed engine version and the last update-check status.

Make the accompanying source archive available when sharing the APK. Never share .tools or signing keys.
