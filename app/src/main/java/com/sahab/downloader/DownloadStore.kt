package com.sahab.downloader

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.provider.MediaStore
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

enum class MediaKind { VIDEO, AUDIO }

data class MediaRequest(
    val url: String,
    val title: String,
    val kind: MediaKind,
    val height: Int = 720,
    val audioQuality: String = "0",
    val socialSessionId: String? = null,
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
    val isLocal: Boolean = false,
)

internal data class LibraryFolder(val id: Long, val name: String, val fileCount: Int)

internal fun checkedFolderName(name: String): String = name.trim().also {
    require(it.isNotEmpty()) { "Enter a folder name." }
    require(it.length <= 4096) { "The folder name is too long." }
}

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
    SQLiteOpenHelper(app, "offline-library.db", null, 6) {
    private val generation = AtomicLong()
    val revision: Long get() = generation.get()
    private val legacyLock = Any()
    private var importedLegacy = false

    init { setWriteAheadLoggingEnabled(true) }

    companion object {
        private const val DISMISSIBLE_QUEUE_JOBS = "queue_hidden = 0 AND state IN ('FAILED', 'CANCELED')"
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
                queued_at INTEGER NOT NULL DEFAULT 0,
                queue_hidden INTEGER NOT NULL DEFAULT 0,
                social_session TEXT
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
                is_local INTEGER NOT NULL DEFAULT 0,
                custom_order INTEGER NOT NULL DEFAULT 0,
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
        createPlaylistExclusions(db)
        createLibraryFolders(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion in 1..5 && newVersion == 6) {
            "Missing offline library migration from $oldVersion to $newVersion"
        }
        if (oldVersion == 1) {
            db.execSQL("ALTER TABLE playlists ADD COLUMN is_local INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE playlists ADD COLUMN custom_order INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion <= 2) db.execSQL("ALTER TABLE jobs ADD COLUMN queue_hidden INTEGER NOT NULL DEFAULT 0")
        if (oldVersion <= 3) createPlaylistExclusions(db)
        if (oldVersion <= 4) createLibraryFolders(db)
        db.execSQL("ALTER TABLE jobs ADD COLUMN social_session TEXT")
    }

    private fun createPlaylistExclusions(db: SQLiteDatabase) = db.execSQL("""
        CREATE TABLE playlist_exclusions (
            playlist_id INTEGER NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
            media_key TEXT NOT NULL,
            PRIMARY KEY (playlist_id, media_key)
        )
    """.trimIndent())

    private fun createLibraryFolders(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE library_folders (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL COLLATE NOCASE UNIQUE
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE folder_jobs (
                folder_id INTEGER NOT NULL REFERENCES library_folders(id) ON DELETE CASCADE,
                job_id INTEGER NOT NULL REFERENCES jobs(id) ON DELETE CASCADE,
                position INTEGER NOT NULL,
                PRIMARY KEY (folder_id, job_id)
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX folder_jobs_job ON folder_jobs(job_id)")
    }

    fun jobs(): List<DownloadJob> = readJobs("SELECT * FROM jobs ORDER BY id DESC")

    internal fun savedJobs(): List<DownloadJob> = readJobs(
        "SELECT * FROM jobs WHERE state = 'COMPLETE' AND uri IS NOT NULL ORDER BY id DESC",
    )

    internal fun savedJob(id: Long): DownloadJob? = readJobs(
        "SELECT * FROM jobs WHERE id = ? AND state = 'COMPLETE' AND uri IS NOT NULL", arrayOf(id.toString()),
    ).firstOrNull()

    internal fun savedFile(request: MediaRequest, key: String = mediaKey(request.url), claimed: Set<Long> = emptySet()): DownloadJob? = readJobs(
        "SELECT * FROM jobs WHERE media_key = ? AND kind = ? AND state = 'COMPLETE' AND uri IS NOT NULL ORDER BY id DESC",
        arrayOf(key, request.kind.name),
    ).firstOrNull { it.id !in claimed && it.matchesQuality(request) }

    internal fun saveImported(request: MediaRequest, file: LibraryFile): Long = transaction { db ->
        saveArchiveJob(db, request, mediaKey(request.url), file)
    }

    internal fun removeSavedFile(id: Long, uri: String): Boolean = transaction { db ->
        val idArg = arrayOf(id.toString())
        val matches = readJobs("SELECT * FROM jobs WHERE id = ? AND state = 'COMPLETE' AND uri = ?",
            arrayOf(id.toString(), uri), db).isNotEmpty()
        if (!matches) return@transaction false
        db.delete("playlist_jobs", "job_id = ?", idArg)
        db.delete("jobs", "id = ?", idArg) == 1
    }

    internal fun savedAudioUri(id: Long): String? = readableDatabase.rawQuery(
        "SELECT uri FROM jobs WHERE id = ? AND kind = 'AUDIO' AND state = 'COMPLETE'",
        arrayOf(id.toString()),
    ).use { if (it.moveToFirst()) it.getString(0) else null }

    internal fun folders(): List<LibraryFolder> = readableDatabase.rawQuery("""
        SELECT library_folders.id, library_folders.name, COUNT(jobs.id)
        FROM library_folders
        LEFT JOIN folder_jobs ON folder_jobs.folder_id = library_folders.id
        LEFT JOIN jobs ON jobs.id = folder_jobs.job_id AND jobs.state = 'COMPLETE' AND jobs.uri IS NOT NULL
        GROUP BY library_folders.id
        ORDER BY library_folders.name
    """.trimIndent(), null).use { cursor ->
        buildList { while (cursor.moveToNext()) add(LibraryFolder(cursor.getLong(0), cursor.getString(1), cursor.getInt(2))) }
    }

    internal fun folderJobs(folderId: Long): List<DownloadJob> = folderMembers(readableDatabase, folderId, savedOnly = true)

    internal fun createFolder(name: String): Long = transaction { db ->
        val clean = checkedFolderName(name)
        require(findFolderId(db, clean) == null) { "A folder with that name already exists." }
        db.insertOrThrow("library_folders", null, ContentValues().apply { put("name", clean) })
    }

    internal fun renameFolder(folderId: Long, name: String): Boolean = transaction { db ->
        val clean = checkedFolderName(name)
        val existing = findFolderId(db, clean)
        require(existing == null || existing == folderId) { "A folder with that name already exists." }
        db.update("library_folders", ContentValues().apply { put("name", clean) }, "id = ?", arrayOf(folderId.toString())) > 0
    }

    internal fun deleteFolder(folderId: Long): Boolean = transaction { db ->
        db.delete("library_folders", "id = ?", arrayOf(folderId.toString())) > 0
    }

    internal fun addFolderJobs(folderId: Long, jobIds: List<Long>): Int =
        if (jobIds.isEmpty()) 0 else transaction { db -> appendFolderJobs(db, folderId, jobIds, savedOnly = true) }

    internal fun removeFolderJobs(folderId: Long, jobIds: List<Long>): Int {
        if (jobIds.isEmpty()) return 0
        return transaction { db ->
            jobIds.distinct().chunked(400).sumOf { chunk ->
                val placeholders = List(chunk.size) { "?" }.joinToString()
                db.delete("folder_jobs", "folder_id = ? AND job_id IN ($placeholders)",
                    arrayOf(folderId.toString(), *chunk.map(Long::toString).toTypedArray()))
            }
        }
    }

    private fun appendFolderJobs(db: SQLiteDatabase, folderId: Long, jobIds: List<Long>, savedOnly: Boolean): Int {
        if (jobIds.isEmpty()) return 0
        var position = db.rawQuery("SELECT COALESCE(MAX(position), -1) + 1 FROM folder_jobs WHERE folder_id = ?",
            arrayOf(folderId.toString())).use { it.moveToFirst(); it.getLong(0) }
        val saved = if (savedOnly) "AND state = 'COMPLETE' AND uri IS NOT NULL" else ""
        return db.compileStatement("""
            INSERT OR IGNORE INTO folder_jobs (folder_id, job_id, position)
            SELECT ?, id, ? FROM jobs
            WHERE id = ? $saved AND EXISTS (SELECT 1 FROM library_folders WHERE id = ?)
        """.trimIndent()).use { statement ->
            statement.bindLong(1, folderId)
            statement.bindLong(4, folderId)
            var added = 0
            for (jobId in jobIds.distinct()) {
                statement.bindLong(2, position)
                statement.bindLong(3, jobId)
                if (statement.executeInsert() != -1L) {
                    position++
                    added++
                }
            }
            added
        }
    }

    private fun folderMembers(db: SQLiteDatabase, folderId: Long, savedOnly: Boolean): List<DownloadJob> {
        val saved = if (savedOnly) "AND jobs.state = 'COMPLETE' AND jobs.uri IS NOT NULL" else ""
        return readJobs("""
            SELECT jobs.* FROM folder_jobs JOIN jobs ON jobs.id = folder_jobs.job_id
            WHERE folder_jobs.folder_id = ? $saved ORDER BY folder_jobs.position, jobs.id
        """.trimIndent(), arrayOf(folderId.toString()), db)
    }

    private fun findFolderId(db: SQLiteDatabase, name: String): Long? = db.rawQuery(
        "SELECT id FROM library_folders WHERE name = ?", arrayOf(name),
    ).use { if (it.moveToFirst()) it.getLong(0) else null }

    fun queueJobs(): List<DownloadJob> = readJobs("""
        SELECT * FROM jobs WHERE state != 'COMPLETE' AND queue_hidden = 0
        ORDER BY CASE state WHEN 'RUNNING' THEN 0 WHEN 'QUEUED' THEN 1 ELSE 2 END,
                 CASE WHEN state = 'QUEUED' THEN queued_at END,
                 CASE WHEN state = 'QUEUED' THEN id ELSE -id END
    """.trimIndent())

    fun playlists(): List<SavedPlaylist> = readableDatabase.rawQuery("SELECT * FROM playlists ORDER BY id DESC", null)
        .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.playlist()) } }

    fun playlistJobs(id: Long): List<DownloadJob> = readJobs(
        "SELECT jobs.* FROM playlist_jobs JOIN jobs ON jobs.id = job_id WHERE playlist_id = ? ORDER BY position",
        arrayOf(id.toString()),
    )

    fun hasPending(): Boolean = readableDatabase.rawQuery(
        "SELECT id FROM jobs WHERE state IN ('QUEUED', 'RUNNING') UNION ALL SELECT id FROM playlists WHERE is_local = 0 AND sync_state != 'IDLE' LIMIT 1",
        null,
    ).use { it.moveToFirst() }

    fun enqueue(request: MediaRequest): Long = transaction { db ->
        request.validateSocialSession(request.socialSessionId)
        val matches = matching(db, request).filter { it.matchesQuality(request) }
        matches.firstOrNull { it.state in inFlightStates && it.request.socialSessionId == request.socialSessionId }?.id
            ?: matches.firstOrNull(::isMissingArchiveJob)?.let {
                db.update("jobs", queuedValues("Waiting to download", request.socialSessionId), "id = ?", arrayOf(it.id.toString()))
                it.id
            } ?: db.insertOrThrow("jobs", null, request.values())
    }

    fun savePlaylist(url: String, title: String, kind: MediaKind, height: Int, audioQuality: String): Long {
        val playlistHeight = if (kind == MediaKind.AUDIO) 0 else height
        val playlistAudioQuality = if (kind == MediaKind.VIDEO) "0" else audioQuality
        return transaction { db ->
            val existing = db.rawQuery("SELECT id FROM playlists WHERE is_local = 0 AND url = ? AND kind = ? AND height = ? AND audio_quality = ?",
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

    fun createLocalPlaylist(title: String, kind: MediaKind): Long {
        val name = title.trim()
        require(name.isNotEmpty()) { "Enter a playlist name" }
        return transaction { db ->
            db.insertOrThrow("playlists", null, ContentValues().apply {
                put("url", "local:${UUID.randomUUID()}")
                put("title", name)
                put("custom_title", 1)
                put("kind", kind.name)
                put("height", 0)
                put("audio_quality", "0")
                put("message", "")
                put("is_local", 1)
            })
        }
    }

    fun addPlaylistJobs(playlistId: Long, jobIds: List<Long>): Int {
        if (jobIds.isEmpty()) return 0
        return transaction { db ->
            val listId = arrayOf(playlistId.toString())
            val kind = db.rawQuery("SELECT kind FROM playlists WHERE id = ? AND is_local = 1", listId)
                .use { if (it.moveToFirst()) it.getString(0) else null } ?: return@transaction 0
            var nextPosition = db.rawQuery(
                "SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_jobs WHERE playlist_id = ?", listId,
            ).use { it.moveToFirst(); it.getLong(0) }
            var added = 0
            db.compileStatement("""
                INSERT OR IGNORE INTO playlist_jobs (playlist_id, job_id, position)
                SELECT ?, id, ? FROM jobs WHERE id = ? AND kind = ? AND state = 'COMPLETE' AND uri IS NOT NULL
            """.trimIndent()).use { append ->
                append.bindLong(1, playlistId)
                append.bindString(4, kind)
                for (jobId in jobIds.distinct()) {
                    append.bindLong(2, nextPosition)
                    append.bindLong(3, jobId)
                    if (append.executeInsert() != -1L) {
                        nextPosition++
                        added++
                    }
                }
            }
            added
        }
    }

    fun removePlaylistJob(playlistId: Long, jobId: Long): Boolean = transaction { db ->
        val listId = playlistId.toString()
        val isLocal = db.rawQuery("SELECT is_local FROM playlists WHERE id = ?", arrayOf(listId))
            .use { if (it.moveToFirst()) it.getInt(0) != 0 else null } ?: return@transaction false
        if (isLocal) {
            return@transaction db.delete("playlist_jobs", "playlist_id = ? AND job_id = ?", arrayOf(listId, jobId.toString())) > 0
        }
        val key = db.rawQuery("SELECT media_key FROM jobs WHERE id = ?", arrayOf(jobId.toString()))
            .use { if (it.moveToFirst()) it.getString(0) else null } ?: return@transaction false
        // A sync may replace the download job ID while the playlist menu is open.
        val removed = db.delete(
            "playlist_jobs", "playlist_id = ? AND job_id IN (SELECT id FROM jobs WHERE media_key = ?)",
            arrayOf(listId, key),
        )
        if (removed > 0) db.execSQL(
            "INSERT OR IGNORE INTO playlist_exclusions (playlist_id, media_key) VALUES (?, ?)",
            arrayOf(playlistId, key),
        )
        removed > 0
    }

    fun reorderPlaylist(playlistId: Long, orderedJobIds: List<Long>): Boolean = transaction { db ->
        val listId = arrayOf(playlistId.toString())
        val isLocal = db.rawQuery("SELECT is_local FROM playlists WHERE id = ?", listId)
            .use { if (it.moveToFirst()) it.getInt(0) != 0 else null } ?: return@transaction false
        val currentOrder = db.rawQuery(
            "SELECT job_id FROM playlist_jobs WHERE playlist_id = ? ORDER BY position", listId,
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) } }
        // A sync or an edit on another screen can add or remove items while the order editor is open.
        val existing = currentOrder.toSet()
        val replacements = if (isLocal) emptyMap() else linkedJobReplacements(
            db, playlistId, orderedJobIds.filterNot(existing::contains).distinct(),
        )
        val requested = orderedJobIds.mapNotNull { if (it in existing) it else replacements[it] }
        val order = (requested + currentOrder).distinct()
        if (order != currentOrder) replacePlaylistJobs(db, playlistId, order)
        if (requested.isNotEmpty()) {
            db.update("playlists", ContentValues().apply { put("custom_order", 1) }, "id = ?", listId)
        }
        true
    }

    private fun linkedJobReplacements(db: SQLiteDatabase, playlistId: Long, staleIds: List<Long>): Map<Long, Long> = buildMap {
        for (ids in staleIds.chunked(400)) {
            val placeholders = List(ids.size) { "?" }.joinToString()
            db.rawQuery("""
                SELECT previous_job.id, current_job.id
                FROM jobs AS previous_job
                JOIN jobs AS current_job
                    ON current_job.media_key = previous_job.media_key AND current_job.kind = previous_job.kind
                JOIN playlist_jobs AS membership ON membership.job_id = current_job.id AND membership.playlist_id = ?
                WHERE previous_job.id IN ($placeholders)
                ORDER BY membership.position
            """.trimIndent(), arrayOf(playlistId.toString(), *ids.map(Long::toString).toTypedArray())).use { cursor ->
                while (cursor.moveToNext()) putIfAbsent(cursor.getLong(0), cursor.getLong(1))
            }
        }
    }

    fun renamePlaylist(playlistId: Long, title: String): Boolean {
        val name = title.trim()
        if (name.isEmpty()) return false
        val updated = writableDatabase.update("playlists", ContentValues().apply {
            put("title", name)
            put("custom_title", 1)
        }, "id = ?", arrayOf(playlistId.toString())) > 0
        if (updated) generation.incrementAndGet()
        return updated
    }

    fun requestSync(id: Long) = updatePlaylist(id, "WAITING", "Waiting to sync", "IDLE")

    fun removePlaylist(id: Long): Boolean {
        val deleted = writableDatabase.delete("playlists", "id = ? AND sync_state != 'RUNNING'", arrayOf(id.toString())) > 0
        if (deleted) generation.incrementAndGet()
        return deleted
    }

    fun retry(id: Long, socialSessionId: String? = null): Boolean = transaction { db ->
        val args = arrayOf(id.toString())
        val failed = "id = ? AND state IN ('FAILED', 'CANCELED')"
        val job = readJobs("SELECT * FROM jobs WHERE $failed", args, db).firstOrNull() ?: return@transaction false
        job.request.validateSocialSession(socialSessionId)
        val height = DownloadLinks.retryHeight(job.request)
        db.update("jobs", queuedValues("Waiting to download", socialSessionId).apply { put("height", height) }, failed, args) == 1
    }

    fun dismissQueueJob(id: Long): Boolean = hideFinishedQueueJobs(id) > 0

    fun clearFinishedQueue(): Int = hideFinishedQueueJobs(null)

    private fun hideFinishedQueueJobs(id: Long?): Int {
        val filter = if (id == null) DISMISSIBLE_QUEUE_JOBS else "id = ? AND $DISMISSIBLE_QUEUE_JOBS"
        val args = id?.let { arrayOf(it.toString()) }
        val dismissed = writableDatabase.update("jobs", ContentValues(1).apply {
            put("queue_hidden", 1)
        }, filter, args)
        if (dismissed > 0) generation.incrementAndGet()
        return dismissed
    }

    fun cancelQueued(id: Long) = updateJob(id, "state = 'QUEUED'", resultValues(DownloadState.CANCELED, "Canceled"))

    internal fun takeSync(): SavedPlaylist? = transaction { db ->
        val playlist = db.rawQuery("SELECT * FROM playlists WHERE is_local = 0 AND sync_state = 'WAITING' ORDER BY id LIMIT 1", null)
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
            val id = arrayOf(playlist.id.toString())
            val customOrder = db.rawQuery(
                "SELECT custom_order FROM playlists WHERE id = ? AND is_local = 0 AND sync_state = 'RUNNING'", id,
            ).use { if (it.moveToFirst()) it.getInt(0) != 0 else null }
                ?: return@transaction "Playlist sync was interrupted"
            val excluded = db.rawQuery("SELECT media_key FROM playlist_exclusions WHERE playlist_id = ?", id)
                .use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }
            var queued = 0
            var saved = 0
            var waiting = 0
            val previous = playlistJobs(playlist.id)
            val refreshed = linkedMapOf<String, Long>()
            for (request in requests) {
                val key = mediaKey(request.url)
                if (key in excluded) continue
                val jobs = matching(db, request)
                val downloaded = jobs.firstOrNull { it.state == DownloadState.COMPLETE && it.uri in availableFiles }
                val pending = jobs.firstOrNull { it.state in inFlightStates && it.request.socialSessionId == null && it.matchesQuality(request) }
                when {
                    downloaded != null -> { refreshed[key] = downloaded.id; saved++ }
                    pending != null -> { refreshed[key] = pending.id; waiting++ }
                    else -> {
                        val failed = jobs.firstOrNull {
                            it.matchesQuality(request) && (it.state in retryableStates ||
                                (it.state == DownloadState.COMPLETE && it.uri !in availableFiles))
                        }
                        val jobId = if (failed == null) db.insertOrThrow("jobs", null, request.values()) else {
                            db.update("jobs", queuedValues("Waiting to download"), "id = ?", arrayOf(failed.id.toString()))
                            failed.id
                        }
                        refreshed[key] = jobId
                        queued++
                    }
                }
            }
            for (job in previous) {
                val key = mediaKey(job.request.url)
                if (job.state == DownloadState.COMPLETE && key !in excluded) refreshed.putIfAbsent(key, job.id)
            }
            val previousKeys = if (customOrder) previous.map { mediaKey(it.request.url) } else emptyList()
            replacePlaylistJobs(db, playlist.id, mergeSyncedPlaylistOrder(previousKeys, refreshed))
            val message = buildList {
                if (queued > 0) add("$queued added to queue")
                if (saved > 0) add("$saved already offline")
                if (waiting > 0) add("$waiting already in queue")
                if (snapshot.unavailable > 0) add("${snapshot.unavailable} unavailable")
            }.joinToString(" · ").ifBlank { "No downloadable items found" }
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

    private fun replacePlaylistJobs(db: SQLiteDatabase, playlistId: Long, jobIds: List<Long>) {
        db.delete("playlist_jobs", "playlist_id = ?", arrayOf(playlistId.toString()))
        jobIds.forEachIndexed { position, jobId ->
            db.insertOrThrow("playlist_jobs", null, ContentValues().apply {
                put("playlist_id", playlistId)
                put("job_id", jobId)
                put("position", position)
            })
        }
    }

    internal fun playlistArchive(includeMedia: Boolean): ArchiveSnapshot = transaction { db ->
        val tracks = linkedMapOf<Long, ArchiveTrack>()
        fun add(job: DownloadJob): Long {
            if (job.id in tracks) return job.id
            val key = db.rawQuery("SELECT media_key FROM jobs WHERE id = ?", arrayOf(job.id.toString())).use {
                check(it.moveToFirst()); it.getString(0)
            }
            tracks.putIfAbsent(job.id, ArchiveTrack(job.id, job.request.copy(socialSessionId = null), key, if (includeMedia) job.uri else null))
            return job.id
        }
        val playlists = db.rawQuery("SELECT * FROM playlists ORDER BY id", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val playlist = cursor.playlist()
                    val excluded = db.rawQuery("SELECT media_key FROM playlist_exclusions WHERE playlist_id = ?",
                        arrayOf(playlist.id.toString())).use { rows ->
                        buildList { while (rows.moveToNext()) add(rows.getString(0)) }
                    }
                    add(ArchivePlaylist(cursor.string("url").orEmpty(), playlist.title, playlist.kind, playlist.height,
                        playlist.audioQuality, cursor.int("custom_title") != 0, cursor.int("custom_order") != 0,
                        this@DownloadStore.playlistJobs(playlist.id).map { add(it) }, excluded))
                }
            }
        }
        val folders = db.rawQuery("SELECT id, name FROM library_folders ORDER BY id", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val memberIds = folderMembers(db, cursor.getLong(0), savedOnly = false).map { add(it) }
                    add(ArchiveFolder(cursor.getString(1), memberIds))
                }
            }
        }
        if (includeMedia) savedJobs().forEach { add(it) }
        ArchiveSnapshot(playlists, tracks.values.toList(), folders)
    }

    internal fun restoreArchive(snapshot: ArchiveSnapshot, files: Map<Long, LibraryFile>): Int = transaction { db ->
        val used = mutableSetOf<Long>()
        val remapped = snapshot.tracks.associate { track ->
            val id = saveArchiveJob(db, track.request, track.key, files[track.id], used)
            used.add(id)
            track.id to id
        }
        var restored = 0
        for (playlist in snapshot.playlists) {
            val existing = db.rawQuery(
                "SELECT id, sync_state FROM playlists WHERE url = ? AND kind = ? AND height = ? AND audio_quality = ?",
                arrayOf(playlist.source, playlist.kind.name, playlist.height.toString(), playlist.quality),
            ).use { if (it.moveToFirst()) it.getLong(0) to it.getString(1) else null }
            if (existing?.second == "RUNNING") continue
            val id = existing?.first ?: db.insertOrThrow("playlists", null, ContentValues().apply {
                put("url", playlist.source)
                put("title", playlist.title)
                put("kind", playlist.kind.name)
                put("height", playlist.height)
                put("audio_quality", playlist.quality)
                put("custom_title", if (playlist.customTitle) 1 else 0)
                put("is_local", if (playlist.source.startsWith("local:")) 1 else 0)
                if (playlist.source.startsWith("local:")) put("message", "")
            })
            playlist.excluded.forEach { key -> db.execSQL(
                "INSERT OR IGNORE INTO playlist_exclusions (playlist_id, media_key) VALUES (?, ?)", arrayOf<Any>(id, key),
            ) }
            val order = (playlist.members.map(remapped::getValue) + playlistJobs(id).map(DownloadJob::id)).distinct()
            replacePlaylistJobs(db, id, order)
            db.execSQL("""DELETE FROM playlist_jobs WHERE playlist_id = ? AND job_id IN (
                SELECT jobs.id FROM jobs JOIN playlist_exclusions ON jobs.media_key = playlist_exclusions.media_key
                WHERE playlist_exclusions.playlist_id = ?
            )""".trimIndent(), arrayOf(id, id))
            if (playlist.customOrder) db.execSQL("UPDATE playlists SET custom_order = 1 WHERE id = ?", arrayOf(id))
            restored++
        }
        for (folder in snapshot.folders) {
            val id = findFolderId(db, folder.name) ?: db.insertOrThrow("library_folders", null, ContentValues().apply {
                put("name", folder.name)
            })
            appendFolderJobs(db, id, folder.members.map(remapped::getValue), savedOnly = false)
        }
        restored
    }

    private fun saveArchiveJob(
        db: SQLiteDatabase, request: MediaRequest, key: String, file: LibraryFile?, claimed: Set<Long> = emptySet(),
    ): Long {
        val existing = readJobs("SELECT * FROM jobs WHERE media_key = ? AND kind = ? ORDER BY id DESC",
            arrayOf(key, request.kind.name), db).filter { it.id !in claimed && it.matchesQuality(request) }
        val match = if (file == null) existing.firstOrNull { it.uri != null || it.state in inFlightStates || isMissingArchiveJob(it) }
            else existing.firstOrNull { isMissingArchiveJob(it) || (file.replaces != null && it.uri == file.replaces) }
        if (file == null && match != null) return match.id
        val values = request.values().apply {
            put("media_key", key)
            put("state", DownloadState.COMPLETE.name)
            put("progress", 100)
            put("message", if (file == null) "Media not on this device" else "Saved for offline use")
            put("uri", file?.uri?.toString())
            put("mime", file?.mime)
            put("queue_hidden", 1)
        }
        return if (match == null) db.insertOrThrow("jobs", null, values) else {
            db.update("jobs", values, "id = ?", arrayOf(match.id.toString()))
            match.id
        }
    }

    private fun isMissingArchiveJob(job: DownloadJob) = job.state == DownloadState.COMPLETE && job.uri == null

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
        }, "is_local = 0 AND sync_state = 'RUNNING'", null) > 0) generation.incrementAndGet()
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
        }, "id = ? AND is_local = 0 AND sync_state = ?", arrayOf(id.toString(), current)) > 0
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
        put("social_session", socialSessionId)
    }

    private fun Cursor.job() = DownloadJob(
        getLong(getColumnIndexOrThrow("id")),
        MediaRequest(string("url").orEmpty(), string("title").orEmpty(), MediaKind.valueOf(string("kind").orEmpty()),
            int("height"), string("audio_quality").orEmpty(), string("social_session")),
        DownloadState.valueOf(string("state").orEmpty()), int("progress"), string("message").orEmpty(),
        string("uri"), string("mime"), string("error_details"),
    )

    private fun Cursor.playlist(): SavedPlaylist {
        val local = int("is_local") != 0
        return SavedPlaylist(
            getLong(getColumnIndexOrThrow("id")), if (local) "" else string("url").orEmpty(), string("title").orEmpty(),
            MediaKind.valueOf(string("kind").orEmpty()), int("height"), string("audio_quality").orEmpty(),
            string("sync_state") != "IDLE", string("message").orEmpty(), local,
        )
    }

    private fun Cursor.string(column: String): String? = getString(getColumnIndexOrThrow(column))
    private fun Cursor.int(column: String): Int = getInt(getColumnIndexOrThrow(column))
    private fun DownloadJob.matchesQuality(media: MediaRequest) = when (media.kind) {
        MediaKind.VIDEO -> request.height == media.height
        MediaKind.AUDIO -> request.audioQuality == media.audioQuality
    }

    private fun mediaKey(url: String) = YouTubeLink.videoId(url)?.let { "youtube:$it" } ?: url

    private fun queuedValues(message: String, socialSessionId: String? = null) = resultValues(DownloadState.QUEUED, message).apply {
        put("queued_at", System.currentTimeMillis())
        put("queue_hidden", 0)
        put("social_session", socialSessionId)
    }

    private fun resultValues(state: DownloadState, message: String, progress: Int = -1) = ContentValues().apply {
        put("state", state.name)
        put("message", message)
        put("progress", progress)
        putNull("uri")
        putNull("mime")
        putNull("error_details")
        if (state !in inFlightStates) putNull("social_session")
    }

    private fun MediaRequest.validateSocialSession(id: String?) {
        if (id == null) return
        require(kind == MediaKind.VIDEO && SocialCookies.isSessionId(id) && SocialCookiePlatform.forUrl(url) != null) {
            "Choose a supported HTTPS social video link to use a browser session."
        }
    }
}

internal fun mergeSyncedPlaylistOrder(previousKeys: List<String>, refreshed: Map<String, Long>): List<Long> {
    val remaining = refreshed.toMutableMap()
    return previousKeys.mapNotNull(remaining::remove) + remaining.values
}

private val inFlightStates = setOf(DownloadState.QUEUED, DownloadState.RUNNING)
private val retryableStates = setOf(DownloadState.FAILED, DownloadState.CANCELED)
