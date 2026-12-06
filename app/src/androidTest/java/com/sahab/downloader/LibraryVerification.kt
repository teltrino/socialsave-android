package com.sahab.downloader

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.sahab.downloader.core.media.MediaKind
import com.sahab.downloader.core.playlist.LinkedPlaylist
import com.sahab.downloader.core.playlist.PlaylistEntry
import com.sahab.downloader.core.playlist.PlaylistSnapshot
import com.sahab.downloader.core.playlist.SyncPlaylist
import com.sahab.downloader.core.spotify.SpotifyLink

internal class LibraryVerification(private val target: Context, private val fixtures: Context) {
    private val store = DownloadStore.get(target)
    private val library = LibraryMedia(target)
    private val archive = PlaylistArchive(target)

    fun run() {
        val original = document("Round trip.mp3", "audio/mpeg")
        val metadata = document("Tellawy playlists verification.zip", "application/zip")
        val complete = document("Tellawy library verification.zip", "application/zip")
        try {
            target.contentResolver.openOutputStream(original)!!.use { output ->
                fixtures.assets.open("capture/audio.mp3").use { it.copyTo(output) }
            }
            check(library.import(original))
            check(!library.import(original))
            val first = store.savedJobs().single()
            check(first.uri != original.toString())
            check(library.storage().single().bytes == library.size(original))
            val playlist = store.createLocalPlaylist("Device migration", MediaKind.AUDIO)
            check(store.addPlaylistJobs(playlist, listOf(first.id)) == 1)
            check(archive.export(metadata, false) == ArchiveResult(1, 0))
            check(archive.export(complete, true) == ArchiveResult(1, 1))

            val bookmarks = androidPlaybackBookmarks(target)
            bookmarks.save(first.id, 10_000)
            check(androidPlaybackBookmarks(target).position(first.id) == 10_000L)
            check(library.delete(first))
            check(library.canRead(original) && bookmarks.position(first.id) == 0L)
            check(store.playlistJobs(playlist).isEmpty())
            check(store.removePlaylist(playlist))

            check(archive.restore(metadata) == ArchiveResult(1, 0))
            val restored = store.playlists().single()
            val placeholder = store.playlistJobs(restored.id).single()
            check(placeholder.uri == null && store.savedJobs().isEmpty())
            check(library.import(original))
            check(store.playlistJobs(restored.id).single().id == placeholder.id)
            check(library.delete(store.savedJobs().single()))

            check(archive.restore(complete) == ArchiveResult(1, 1))
            val restoredFile = store.playlistJobs(restored.id).single()
            check(restoredFile.request.title == "Round trip" && restoredFile.uri != null)
            check(archive.restore(complete) == ArchiveResult(1, 0))
            check(store.savedJobs().single().id == restoredFile.id)
            check(library.delete(restoredFile))
            check(store.removePlaylist(restored.id))
        } finally {
            listOf(original, metadata, complete).forEach { target.contentResolver.delete(it, null, null) }
        }
        verifyFolders()
        verifyLinkedSync()
        verifySpotifyPlaylistBackup()
    }

    private fun verifySpotifyPlaylistBackup() {
        val playlist = checkNotNull(SpotifyLink.parse("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"))
        val track = checkNotNull(SpotifyLink.parse("https://open.spotify.com/track/1VsTvfmPwrJxIP5idldxX7"))
        val html = """
            <script id="__NEXT_DATA__" type="application/json">
            {"props":{"pageProps":{"state":{"data":{"entity":{"uri":"${playlist.key}","title":"Spotify test",
            "trackList":[{"uri":"${track.key}","title":"Test track","subtitle":"Test artist"},
            {"uri":"spotify:episode:1VsTvfmPwrJxIP5idldxX7","title":"Episode"}]}}}}}}
            </script>
        """.trimIndent()
        val snapshot = SpotifyCatalog.playlist(SpotifyCatalog.readEntity(html, playlist))
        check(snapshot.entries.single().mediaKey == track.key && snapshot.unavailable == 1)

        val id = store.savePlaylist(playlist.url, "", MediaKind.AUDIO, 0, "0")
        val selection = LinkedPlaylist(id, playlist.url, MediaKind.AUDIO, 0, "0")
        check(store.requestSync(id) && store.takeSync()?.id == id)
        val sync = SyncPlaylist(store)
        check(sync.execute(selection) { snapshot }?.queued == 1)
        check(store.requestSync(id) && store.takeSync()?.id == id)
        check(sync.execute(selection) { snapshot }?.waiting == 1)

        val backup = document("Spotify playlist verification.zip", "application/zip")
        try {
            check(archive.export(backup, false) == ArchiveResult(1, 0))
            check(store.removePlaylist(id))
            check(archive.restore(backup) == ArchiveResult(1, 0))
            val restored = store.playlists().single()
            check(restored.url == playlist.url && store.playlistJobs(restored.id).single().request.url == track.url)
            check(store.removePlaylist(restored.id))
        } finally {
            target.contentResolver.delete(backup, null, null)
        }
    }

    private fun verifyLinkedSync() {
        val source = "https://www.youtube.com/playlist?list=PL-TellawyVerification"
        val firstUrl = "https://www.youtube.com/watch?v=aqz-KE-bpKQ"
        val first = PlaylistEntry(mediaKey(firstUrl), firstUrl, "First")
        val secondUrl = "https://www.youtube.com/watch?v=ODDRRXMi22E"
        val second = PlaylistEntry(mediaKey(secondUrl), secondUrl, "Second")
        val id = store.savePlaylist(source, "Custom title", MediaKind.AUDIO, 0, "0")
        val playlist = LinkedPlaylist(id, source, MediaKind.AUDIO, 0, "0")
        val sync = SyncPlaylist(store)

        check(store.requestSync(id) && store.takeSync()?.id == id)
        val initial = checkNotNull(sync.execute(playlist) { PlaylistSnapshot("Source title", listOf(first, second), 0) })
        check(initial.queued == 2 && store.playlistJobs(id).map(DownloadJob::id) == initial.jobIds)
        check(store.reorderPlaylist(id, initial.jobIds.asReversed()))
        check(store.requestSync(id) && store.takeSync()?.id == id)

        val before = store.jobs()
        check(runCatching {
            store.commitSync(id, "Ignored title") { editor ->
                editor.insert(before.first().request.copy(url = "https://youtu.be/12345678901"))
                error("Force a rollback before updating membership")
            }
        }.isFailure)
        check(store.jobs() == before)

        val refreshed = checkNotNull(sync.execute(playlist) { PlaylistSnapshot("New source title", listOf(first, second), 0) })
        check(refreshed.queued == 0 && refreshed.waiting == 2 && store.jobs() == before)
        check(store.playlistJobs(id).map(DownloadJob::id) == initial.jobIds.asReversed())
        check(store.playlists().single().title == "Custom title")
        check(store.removePlaylist(id))
    }

    private fun verifyFolders() {
        val audio = document("Folder audio.mp3", "audio/mpeg")
        val video = document("Folder video.mp4", "video/mp4")
        val metadata = document("Tellawy folders metadata verification.zip", "application/zip")
        val complete = document("Tellawy folders verification.zip", "application/zip")
        try {
            listOf(audio to "audio.mp3", video to "video.mp4").forEach { (uri, asset) ->
                checkNotNull(target.contentResolver.openOutputStream(uri)).use { output ->
                    fixtures.assets.open("capture/$asset").use { it.copyTo(output) }
                }
                check(library.import(uri))
            }
            val audioJob = store.savedJobs().single { it.request.kind == MediaKind.AUDIO }
            val videoJob = store.savedJobs().single { it.request.kind == MediaKind.VIDEO }
            val folder = store.createFolder("  Course  ")
            val reference = store.createFolder("Reference")
            check(runCatching { store.createFolder("course") }.isFailure)
            check(store.renameFolder(folder, "Course notes"))
            check(store.addFolderJobs(folder, listOf(videoJob.id, audioJob.id, videoJob.id)) == 2)
            check(store.addFolderJobs(reference, listOf(videoJob.id)) == 1)
            check(store.addFolderJobs(folder, listOf(videoJob.id, Long.MAX_VALUE)) == 0)
            check(store.folderJobs(folder).map(DownloadJob::id) == listOf(videoJob.id, audioJob.id))
            check(store.folders().single { it.id == folder } == LibraryFolder(folder, "Course notes", 2))
            check(archive.export(metadata, false) == ArchiveResult(0, 0, folders = 2))
            check(archive.export(complete, true) == ArchiveResult(0, 2, folders = 2))

            check(store.removeFolderJobs(folder, listOf(audioJob.id, audioJob.id)) == 1)
            check(store.savedJob(audioJob.id) != null)
            check(store.addFolderJobs(folder, listOf(audioJob.id)) == 1)
            check(library.delete(videoJob))
            check(store.folderJobs(folder).single().id == audioJob.id && store.folderJobs(reference).isEmpty())
            check(store.deleteFolder(folder) && store.deleteFolder(reference))
            check(store.savedJob(audioJob.id) != null && library.delete(audioJob))

            check(archive.restore(metadata) == ArchiveResult(0, 0, folders = 2))
            check(store.folders().all { it.fileCount == 0 })
            check(archive.restore(complete) == ArchiveResult(0, 2, folders = 2))
            val folders = store.folders()
            val restored = folders.single { it.name == "Course notes" }
            val restoredReference = folders.single { it.name == "Reference" }
            val members = store.folderJobs(restored.id)
            check(members.map { it.request.kind } == listOf(MediaKind.VIDEO, MediaKind.AUDIO))
            check(store.folderJobs(restoredReference.id).single().id == members.first().id)
            check(archive.restore(complete) == ArchiveResult(0, 0, folders = 2))
            check(store.savedJobs().size == 2)
            folders.forEach { check(store.deleteFolder(it.id)) }
            store.savedJobs().forEach { check(library.delete(it)) }
        } finally {
            listOf(audio, video, metadata, complete).forEach { target.contentResolver.delete(it, null, null) }
        }
    }

    private fun document(name: String, mime: String): Uri = checkNotNull(target.contentResolver.insert(
        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
        ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/Tellawy verification")
        },
    ))
}
