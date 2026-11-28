package com.sahab.downloader

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.provider.MediaStore
import java.util.concurrent.atomic.AtomicLong

enum class MediaKind { VIDEO, AUDIO }

data class MediaRequest(
    val url: String,
    val title: String,
    val kind: MediaKind,
    val height: Int = 720,
    val audioQuality: String = "0",
)

enum class DownloadState { QUEUED, RUNNING, COMPLETE, FAILED, CANCELED }

data class DownloadJob(
    val id: Long,
    val request: MediaRequest,
    val state: DownloadState,
    val progress: Int,
    val message: String,
    val uri: String?,
    val mimeType: String?,
    val errorDetails: String? = null,
)

data class SavedPlaylist(
    val id: Long,
    val url: String,
    val title: String,
    val kind: MediaKind,
    val height: Int,
    val audioQuality: String,
    val syncing: Boolean,
    val message: String,
)

private val legacyVideoId = Regex("\\[([a-zA-Z0-9_-]{11})](?: *\\(\\d+\\))?\\.[^.]+$")

internal fun downloadTitle(filename: String): String = filename.substringBeforeLast('.')
    .substringBeforeLast(" [").replace('_', ' ').trim().ifBlank { filename }

internal fun downloadMime(filename: String): String? = when (filename.substringAfterLast('.').lowercase()) {
    "mp3" -> "audio/mpeg"
    "m4a" -> "audio/mp4"
    "opus", "ogg" -> "audio/ogg"
    "mp4" -> "video/mp4"
    "mkv" -> "video/x-matroska"
    "webm" -> "video/webm"
    else -> null
}

class DownloadStore private constructor(private val app: Context) :
    SQLiteOpenHelper(app, "offline-library.db", null, 1) {
    private val generation = AtomicLong()
    val revision: Long get() = generation.get()
    private val legacyLock = Any()
    private var importedLegacy = false

    init { setWriteAheadLoggingEnabled(true) }

    companion object {
        private var instance: DownloadStore? = null

        @Synchronized
        fun get(context: Context): DownloadStore = instance ?: DownloadStore(context.applicationContext).also { store ->
            instance = store
            Thread({ runCatching { store.importLegacy() } }, "offline-library-import").start()
        }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE jobs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                url TEXT NOT NULL,
                media_key TEXT NOT NULL,
                title TEXT NOT NULL,
                kind TEXT NOT NULL,
                height INTEGER NOT NULL,
                audio_quality TEXT NOT NULL,
                state TEXT NOT NULL DEFAULT 'QUEUED',
                progress INTEGER NOT NULL DEFAULT -1,
                message TEXT NOT NULL DEFAULT 'Waiting to download',
                uri TEXT UNIQUE,
                mime TEXT,
                error_details TEXT,
                queued_at INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX jobs_media_key ON jobs(media_key, kind, state)")
        db.execSQL("CREATE INDEX jobs_queue ON jobs(state, queued_at, id)")
        db.execSQL("""
            CREATE TABLE playlists (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                url TEXT NOT NULL,
                title TEXT NOT NULL,
                custom_title INTEGER NOT NULL DEFAULT 0,
                kind TEXT NOT NULL,
                height INTEGER NOT NULL,
                audio_quality TEXT NOT NULL,
                sync_state TEXT NOT NULL DEFAULT 'IDLE',
                message TEXT NOT NULL DEFAULT 'Ready to sync',
                UNIQUE (url, kind, height, audio_quality)
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE playlist_jobs (
                playlist_id INTEGER NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
                job_id INTEGER NOT NULL REFERENCES jobs(id),
                position INTEGER NOT NULL,
                PRIMARY KEY (playlist_id, job_id)
            )
        """.trimIndent())
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Missing offline library migration from $oldVersion to $newVersion")
    }

    fun jobs(): List<DownloadJob> = readJobs("SELECT * FROM jobs ORDER BY id DESC")

    fun queueJobs(): List<DownloadJob> = readJobs("""
        SELECT * FROM jobs WHERE state != 'COMPLETE'
        ORDER BY CASE state WHEN 'RUNNING' THEN 0 WHEN 'QUEUED' THEN 1 ELSE 2 END,
                 CASE WHEN state = 'QUEUED' THEN queued_at END,
                 CASE WHEN state = 'QUEUED' THEN id ELSE -id END
    """.trimIndent())

    internal fun playableAudioJobs(): List<DownloadJob> = readJobs("SELECT * FROM jobs WHERE kind = 'AUDIO' AND state = 'COMPLETE'")

    fun playlists(): List<SavedPlaylist> = readableDatabase.rawQuery("SELECT * FROM playlists ORDER BY id DESC", null)
        .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.playlist()) } }

    fun playlistJobs(id: Long): List<DownloadJob> = readJobs(
        "SELECT jobs.* FROM playlist_jobs JOIN jobs ON jobs.id = job_id WHERE playlist_id = ? ORDER BY position",
        arrayOf(id.toString()),
    )

    fun hasPending(): Boolean = readableDatabase.rawQuery(
        "SELECT id FROM jobs WHERE state IN ('QUEUED', 'RUNNING') UNION ALL SELECT id FROM playlists WHERE sync_state != 'IDLE' LIMIT 1",
        null,
    ).use { it.moveToFirst() }

    fun enqueue(request: MediaRequest): Long = transaction { db ->
        val inFlight = matching(db, request).firstOrNull { it.state in inFlightStates && it.matchesQuality(request) }
        inFlight?.id ?: db.insertOrThrow("jobs", null, request.values())
    }

    fun savePlaylist(url: String, title: String, kind: MediaKind, height: Int, audioQuality: String): Long {
        val playlistHeight = if (kind == MediaKind.AUDIO) 0 else height
        val playlistAudioQuality = if (kind == MediaKind.VIDEO) "0" else audioQuality
        return transaction { db ->
            val existing = db.rawQuery("SELECT id FROM playlists WHERE url = ? AND kind = ? AND height = ? AND audio_quality = ?",
                arrayOf(url, kind.name, playlistHeight.toString(), playlistAudioQuality)).use { if (it.moveToFirst()) it.getLong(0) else null }
            if (existing != null) {
                if (title.isNotBlank()) db.update("playlists", ContentValues().apply {
                    put("title", title)
                    put("custom_title", 1)
                }, "id = ?", arrayOf(existing.toString()))
                existing
            } else db.insertOrThrow("playlists", null, ContentValues().apply {
                put("url", url)
                put("title", title)
                put("custom_title", if (title.isNotBlank()) 1 else 0)
                put("kind", kind.name)
                put("height", playlistHeight)
                put("audio_quality", playlistAudioQuality)
            })
        }
    }

    fun requestSync(id: Long) = updatePlaylist(id, "WAITING", "Waiting to sync", "IDLE")

    fun removePlaylist(id: Long): Boolean {
        val deleted = writableDatabase.delete("playlists", "id = ? AND sync_state != 'RUNNING'", arrayOf(id.toString())) > 0
        if (deleted) generation.incrementAndGet()
        return deleted
    }

    fun retry(id: Long) = updateJob(id, "state IN ('FAILED', 'CANCELED')", queuedValues("Waiting to download"))

    fun cancelQueued(id: Long) = updateJob(id, "state = 'QUEUED'", resultValues(DownloadState.CANCELED, "Canceled"))

    internal fun takeSync(): SavedPlaylist? = transaction { db ->
        val playlist = db.rawQuery("SELECT * FROM playlists WHERE sync_state = 'WAITING' ORDER BY id LIMIT 1", null)
            .use { if (it.moveToFirst()) it.playlist() else null }
        if (playlist != null) db.update("playlists", ContentValues().apply {
            put("sync_state", "RUNNING")
            put("message", "Checking for new items…")
        }, "id = ?", arrayOf(playlist.id.toString()))
        playlist
    }

    internal fun failSync(id: Long, message: String) = updatePlaylist(id, "IDLE", message, "RUNNING")

    internal fun pauseSync(id: Long) = updatePlaylist(id, "WAITING", "Sync interrupted. Resume the queue to continue.", "RUNNING")

    internal fun finishSync(playlist: SavedPlaylist, snapshot: PlaylistSnapshot): String {
        val requests = snapshot.entries.map { MediaRequest(it.url, it.title, playlist.kind, playlist.height, playlist.audioQuality) }
            .distinctBy { mediaKey(it.url) }
        val availableFiles = matchingCompleteUris(playlist.kind, requests.map { mediaKey(it.url) }.toSet())
        return transaction { db ->
            var queued = 0
            var saved = 0
            var waiting = 0
            val previous = playlistJobs(playlist.id)
            val ordered = linkedSetOf<Long>()
            val requestedKeys = requests.mapTo(mutableSetOf()) { mediaKey(it.url) }
            for (request in requests) {
                val jobs = matching(db, request)
                val downloaded = jobs.firstOrNull { it.state == DownloadState.COMPLETE && it.uri in availableFiles }
                val pending = jobs.firstOrNull { it.state in inFlightStates && it.matchesQuality(request) }
                when {
                    downloaded != null -> { ordered += downloaded.id; saved++ }
                    pending != null -> { ordered += pending.id; waiting++ }
                    else -> {
                        val failed = jobs.firstOrNull {
                            it.matchesQuality(request) && (it.state in retryableStates ||
                                (it.state == DownloadState.COMPLETE && it.uri !in availableFiles))
                        }
                        val id = if (failed == null) db.insertOrThrow("jobs", null, request.values()) else {
                            db.update("jobs", queuedValues("Waiting to download"), "id = ?", arrayOf(failed.id.toString()))
                            failed.id
                        }
                        ordered += id
                        queued++
                    }
                }
            }
            previous.filter { it.state == DownloadState.COMPLETE && mediaKey(it.request.url) !in requestedKeys }
                .forEach { ordered += it.id }
            db.delete("playlist_jobs", "playlist_id = ?", arrayOf(playlist.id.toString()))
            ordered.forEachIndexed { position, jobId ->
                db.insertOrThrow("playlist_jobs", null, ContentValues().apply {
                    put("playlist_id", playlist.id)
                    put("job_id", jobId)
                    put("position", position)
                })
            }
            val message = buildList {
                if (queued > 0) add("$queued added to queue")
                if (saved > 0) add("$saved already offline")
                if (waiting > 0) add("$waiting already in queue")
                if (snapshot.unavailable > 0) add("${snapshot.unavailable} unavailable")
            }.joinToString(" · ").ifBlank { "No downloadable items found" }
            val id = arrayOf(playlist.id.toString())
            if (snapshot.title.isNotBlank()) db.update("playlists", ContentValues().apply {
                put("title", snapshot.title)
            }, "id = ? AND custom_title = 0", id)
            db.update("playlists", ContentValues().apply {
                put("sync_state", "IDLE")
                put("message", message)
            }, "id = ?", id)
            message
        }
    }

    internal fun takeJob(): DownloadJob? = transaction { db ->
        val job = db.rawQuery("SELECT * FROM jobs WHERE state = 'QUEUED' ORDER BY queued_at, id LIMIT 1", null)
            .use { if (it.moveToFirst()) it.job() else null }
        if (job != null) db.update("jobs", resultValues(DownloadState.RUNNING, "Preparing download…"), "id = ?", arrayOf(job.id.toString()))
        job
    }

    internal fun report(id: Long, message: String, progress: Int) = updateJob(id, "state = 'RUNNING'", ContentValues().apply {
        put("message", message)
        put("progress", progress)
    })

    internal fun stagePublishedFile(id: Long, uri: Uri, mime: String) = updateJob(id, "state = 'RUNNING'", ContentValues().apply {
        put("uri", uri.toString())
        put("mime", mime)
    })

    internal fun complete(id: Long, title: String?, uri: Uri, mime: String) = updateJob(id, "state = 'RUNNING'", resultValues(
        DownloadState.COMPLETE, "Saved for offline use", 100,
    ).apply {
        if (!title.isNullOrBlank()) put("title", title)
        put("uri", uri.toString())
        put("mime", mime)
    })

    internal fun fail(id: Long, message: String, details: String) = updateJob(id, "state = 'RUNNING'", resultValues(
        DownloadState.FAILED, message,
    ).apply { put("error_details", details) })

    internal fun cancelRunning(id: Long) = updateJob(id, "state = 'RUNNING'", resultValues(DownloadState.CANCELED, "Canceled"))

    internal fun pauseRunning(id: Long) = updateJob(id, "state = 'RUNNING'", resultValues(DownloadState.QUEUED, "Interrupted. Resume the queue to continue."))

    internal fun recoverInterrupted() {
        for (job in readJobs("SELECT * FROM jobs WHERE state = 'RUNNING'")) {
            val uri = job.uri?.let(Uri::parse)
            if (uri != null && job.mimeType != null && fileStatus(uri) == FileStatus.SAVED) {
                complete(job.id, null, uri, job.mimeType)
            } else {
                if (uri != null) runCatching { app.contentResolver.delete(uri, null, null) }
                pauseRunning(job.id)
            }
        }
        if (writableDatabase.update("playlists", ContentValues().apply {
            put("sync_state", "WAITING")
            put("message", "Sync interrupted. Resume the queue to continue.")
        }, "sync_state = 'RUNNING'", null) > 0) generation.incrementAndGet()
    }

    internal fun importLegacy() = synchronized(legacyLock) {
        if (importedLegacy) return@synchronized
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val idColumn = MediaStore.Downloads._ID
        val nameColumn = MediaStore.Downloads.DISPLAY_NAME
        val pathColumn = MediaStore.Downloads.RELATIVE_PATH
        val pendingColumn = MediaStore.Downloads.IS_PENDING
        val files: List<Pair<Long, String>> = try {
            app.contentResolver.query(collection, arrayOf(idColumn, nameColumn),
                "$pathColumn IN (?, ?, ?, ?) AND $pendingColumn = 0",
                arrayOf("Download/Tellawy downloader/", "Download/Sahab/", "Download/Tellawy downloader", "Download/Sahab"),
                "$idColumn ASC",
            )?.use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1).orEmpty()) }
            } ?: return@synchronized
        } catch (_: SecurityException) {
            return@synchronized
        }
        if (files.isNotEmpty()) transaction { db ->
            for ((id, name) in files) {
                val mime = downloadMime(name) ?: continue
                val kind = if (mime.startsWith("audio/")) MediaKind.AUDIO else MediaKind.VIDEO
                val youtubeId = legacyVideoId.find(name)?.groupValues?.get(1)
                val uri = ContentUris.withAppendedId(collection, id).toString()
                val url = youtubeId?.let { "https://www.youtube.com/watch?v=$it" }.orEmpty()
                db.insertWithOnConflict("jobs", null, MediaRequest(url, downloadTitle(name), kind).values().apply {
                    if (url.isEmpty()) put("media_key", uri)
                    put("state", DownloadState.COMPLETE.name)
                    put("progress", 100)
                    put("message", "Saved for offline use")
                    put("uri", uri)
                    put("mime", mime)
                }, SQLiteDatabase.CONFLICT_IGNORE)
            }
        }
        importedLegacy = true
    }

    private fun matchingCompleteUris(kind: MediaKind, keys: Set<String>): Set<String> = readJobs(
        "SELECT * FROM jobs WHERE state = 'COMPLETE' AND kind = ? AND uri IS NOT NULL",
        arrayOf(kind.name),
    ).mapNotNull { job -> job.uri?.takeIf { mediaKey(job.request.url) in keys } }
        .filterTo(mutableSetOf()) { address ->
            val uri = Uri.parse(address)
            fileStatus(uri) == FileStatus.SAVED && runCatching {
                app.contentResolver.openFileDescriptor(uri, "r")?.use { true } == true
            }.getOrDefault(false)
        }

    private fun matching(db: SQLiteDatabase, request: MediaRequest): List<DownloadJob> = readJobs(
        "SELECT * FROM jobs WHERE media_key = ? AND kind = ? ORDER BY id DESC",
        arrayOf(mediaKey(request.url), request.kind.name), db,
    )

    private fun readJobs(sql: String, args: Array<String>? = null, db: SQLiteDatabase = readableDatabase): List<DownloadJob> =
        db.rawQuery(sql, args).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.job()) } }

    private enum class FileStatus { SAVED, PENDING, MISSING }

    private fun fileStatus(uri: Uri): FileStatus = try {
        app.contentResolver.query(uri, arrayOf(MediaStore.Downloads.IS_PENDING), null, null, null)?.use {
            if (!it.moveToFirst()) FileStatus.MISSING else if (it.getInt(0) == 0) FileStatus.SAVED else FileStatus.PENDING
        } ?: FileStatus.MISSING
    } catch (_: SecurityException) {
        FileStatus.MISSING
    }

    private fun updateJob(id: Long, filter: String, values: ContentValues): Boolean {
        val updated = writableDatabase.update("jobs", values, "id = ? AND $filter", arrayOf(id.toString())) > 0
        if (updated) generation.incrementAndGet()
        return updated
    }

    private fun updatePlaylist(id: Long, state: String, message: String, current: String): Boolean {
        val updated = writableDatabase.update("playlists", ContentValues().apply {
            put("sync_state", state)
            put("message", message)
        }, "id = ? AND sync_state = ?", arrayOf(id.toString(), current)) > 0
        if (updated) generation.incrementAndGet()
        return updated
    }

    private inline fun <T> transaction(block: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        val value = try {
            block(db).also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
        generation.incrementAndGet()
        return value
    }

    private fun MediaRequest.values() = ContentValues().apply {
        put("url", url)
        put("media_key", mediaKey(url))
        put("title", title)
        put("kind", kind.name)
        put("height", height)
        put("audio_quality", audioQuality)
        put("queued_at", System.currentTimeMillis())
    }

    private fun Cursor.job() = DownloadJob(
        getLong(getColumnIndexOrThrow("id")),
        MediaRequest(string("url").orEmpty(), string("title").orEmpty(), MediaKind.valueOf(string("kind").orEmpty()),
            int("height"), string("audio_quality").orEmpty()),
        DownloadState.valueOf(string("state").orEmpty()), int("progress"), string("message").orEmpty(),
        string("uri"), string("mime"), string("error_details"),
    )

    private fun Cursor.playlist() = SavedPlaylist(
        getLong(getColumnIndexOrThrow("id")), string("url").orEmpty(), string("title").orEmpty(),
        MediaKind.valueOf(string("kind").orEmpty()), int("height"), string("audio_quality").orEmpty(),
        string("sync_state") != "IDLE", string("message").orEmpty(),
    )

    private fun Cursor.string(column: String): String? = getString(getColumnIndexOrThrow(column))
    private fun Cursor.int(column: String): Int = getInt(getColumnIndexOrThrow(column))
    private fun DownloadJob.matchesQuality(media: MediaRequest) = when (media.kind) {
        MediaKind.VIDEO -> request.height == media.height
        MediaKind.AUDIO -> request.audioQuality == media.audioQuality
    }

    private fun mediaKey(url: String) = YouTubeLink.videoId(url)?.let { "youtube:$it" } ?: url

    private fun queuedValues(message: String) = resultValues(DownloadState.QUEUED, message).apply {
        put("queued_at", System.currentTimeMillis())
    }

    private fun resultValues(state: DownloadState, message: String, progress: Int = -1) = ContentValues().apply {
        put("state", state.name)
        put("message", message)
        put("progress", progress)
        putNull("uri")
        putNull("mime")
        putNull("error_details")
    }
}

private val inFlightStates = setOf(DownloadState.QUEUED, DownloadState.RUNNING)
private val retryableStates = setOf(DownloadState.FAILED, DownloadState.CANCELED)
