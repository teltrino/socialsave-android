# Privacy and network behavior

There is no analytics SDK, advertising SDK, app account, or application backend in this source tree.

- Source websites receive extraction/download requests, including normal request information such as the device's public IP address. YouTube previews use YouTube's oEmbed and thumbnail endpoints. When requested, playlist sync retrieves the saved playlist URL from YouTube.
- Spotify downloads read public track or playlist metadata from Spotify's preview pages and search YouTube for a matching source. The search uses track titles and artist names. Spotify links and playlist membership are stored locally. The feature uses public pages and requires no Spotify sign-in.
- The direct Reel path sends requests to public Facebook pages and Facebook's media CDN on the device.
- Optional Social sessions use a Netscape file picked by the user. Tellawy filters cookies to the chosen platform, encrypts the saved session on the device, and includes it only in the downloads or retries the user explicitly starts with that session. Library backups carry playlist and folder data and optional media files.
- The app checks GitHub for official yt-dlp releases when opened, with a five-minute cooldown for rapid reopens. Newer engines and checksums come from the official project. yt-dlp may fetch its official EJS components when required.
- Preview metadata, playlist names, saved links, playlist membership and order, job state, completed-file references, engine version, and recent error details are stored locally. Media is saved to `Downloads/Tellawy downloader`. Audio playback reads files from the device.
- Copy details places diagnostic text on the clipboard only when requested. Error output can include source URLs; review it before sharing publicly.
- Notifications, foreground-service permissions, and a wake lock support ongoing downloads. Broad file-storage permission is not requested; MediaStore publishes completed files.
- Import reads files you select in Android’s file picker and saves copies in Downloads. Playback bookmarks are stored on the device. Manual backups go to the location you choose and can contain source links, playlist titles, and optional media files.

This describes this app's code, not the practices of third-party websites or the device's operating system.
