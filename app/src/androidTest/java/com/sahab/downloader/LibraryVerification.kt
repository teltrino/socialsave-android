package com.sahab.downloader

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore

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

            val bookmarks = PlaybackBookmarks(target)
            bookmarks.save(first.id, 10_000)
            check(PlaybackBookmarks(target).position(first.id) == 10_000L)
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
