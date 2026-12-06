package com.sahab.downloader

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.sahab.downloader.core.library.DeleteSavedMedia
import com.sahab.downloader.core.media.MediaKind
import com.sahab.downloader.core.media.MediaRequest
import java.io.File
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest

internal data class LibraryFile(val uri: Uri, val mime: String, val replaces: String? = null)
internal data class StoredMedia(val job: DownloadJob, val bytes: Long?)

internal class LibraryMedia(private val app: Context) {
    private val resolver = app.contentResolver
    private val store = DownloadStore.get(app)
    private val deleteSavedMedia = DeleteSavedMedia(store, ::deleteFile) { id -> androidPlaybackBookmarks(app).forget(id) }

    fun name(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()

    fun size(uri: Uri): Long? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0).takeIf { bytes -> bytes >= 0 } else null
        } ?: resolver.openFileDescriptor(uri, "r")?.use { it.statSize.takeIf { bytes -> bytes >= 0 } }
    }.getOrNull()

    fun canRead(uri: Uri): Boolean = runCatching {
        resolver.openInputStream(uri)?.use { true } == true
    }.getOrDefault(false)

    fun storage() = store.savedJobs().map { job -> StoredMedia(job, size(Uri.parse(job.uri))) }
        .sortedByDescending { it.bytes ?: -1L }

    fun import(uri: Uri): Boolean {
        require(uri.scheme == "content") { "Choose a file from Android's file picker." }
        if (store.savedJobs().any { it.uri == uri.toString() }) return false
        val displayName = name(uri) ?: "Imported media"
        val mime = mediaMime(resolver.getType(uri), displayName) ?: error("Choose an audio or video file.")
        val kind = if (mime.startsWith("audio/")) MediaKind.AUDIO else MediaKind.VIDEO
        val staged = File.createTempFile("library-import-", ".tmp", app.cacheDir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val input = resolver.openInputStream(uri) ?: error("Could not read the selected file.")
            DigestInputStream(input, digest).use { source -> staged.outputStream().use { source.copyTo(it) } }
            check(staged.length() > 0) { "The selected file is empty." }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            val request = MediaRequest("local:$hash", displayName.substringBeforeLast('.').ifBlank { displayName }, kind, 0)
            val prior = store.savedFile(request)?.uri
            if (prior?.let { canRead(Uri.parse(it)) } == true) return false
            val file = staged.inputStream().use { publish(displayName, mime, it, staged.length()) }.copy(replaces = prior)
            try {
                store.saveImported(request, file)
            } catch (failure: Exception) {
                discard(file)
                throw failure
            }
            return true
        } finally {
            staged.delete()
        }
    }

    fun publish(name: String, mime: String, input: InputStream, expectedSize: Long?): LibraryFile {
        val available = StatFs(app.filesDir.absolutePath).availableBytes
        check(expectedSize == null || expectedSize in 1..available) { "Not enough free space for this file." }
        val safeName = name.substringAfterLast('/').substringAfterLast('\\').take(180).ifBlank { "Restored media" }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, safeName)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/Tellawy downloader/Imported")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }) ?: error("Could not create a file in Downloads.")
        val file = LibraryFile(uri, mime)
        try {
            val sink = resolver.openOutputStream(uri) ?: error("Could not write to Downloads.")
            var written = 0L
            sink.use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    written += count
                    check(written <= (expectedSize ?: available)) { "Unexpected media size." }
                    output.write(buffer, 0, count)
                }
            }
            check(written > 0 && (expectedSize == null || written == expectedSize)) { "The file was incomplete." }
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) == 1)
            return file
        } catch (failure: Exception) {
            discard(file)
            throw failure
        }
    }

    fun discard(file: LibraryFile) { runCatching { resolver.delete(file.uri, null, null) } }

    fun delete(job: DownloadJob): Boolean = deleteSavedMedia.execute(job.id, job.uri)

    private fun deleteFile(reference: String) {
        val uri = Uri.parse(reference)
        val changed = resolver.delete(uri, null, null)
        if (changed == 0) {
            val missing = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { !it.moveToFirst() } == true
            check(missing) { "Android could not delete this file." }
        }
    }
}

internal fun mediaMime(reported: String?, name: String): String? {
    if (reported?.startsWith("audio/") == true || reported?.startsWith("video/") == true) return reported
    return downloadMime(name) ?: when (name.substringAfterLast('.').lowercase()) {
        "wav" -> "audio/wav"
        "flac" -> "audio/flac"
        "aac" -> "audio/aac"
        "m4v" -> "video/mp4"
        "mov" -> "video/quicktime"
        else -> null
    }
}
