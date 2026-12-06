package com.sahab.downloader

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import com.sahab.downloader.core.media.DownloadLinks
import com.sahab.downloader.core.media.DownloadState
import com.sahab.downloader.core.media.MediaKind
import com.sahab.downloader.core.media.SocialCookiePlatform
import com.sahab.downloader.core.playlist.LinkedPlaylist
import com.sahab.downloader.core.playlist.SyncPlaylist
import com.sahab.downloader.core.spotify.SpotifyLink
import com.sahab.downloader.core.spotify.SpotifyLinkKind
import com.yausername.youtubedl_android.YoutubeDL
import java.io.File
import java.net.HttpURLConnection
import java.util.concurrent.Executors

class DownloadService : Service() {
    companion object {
        private const val CHANNEL = "downloads"
        private const val FOREGROUND_ID = 1
        private const val SUMMARY_ID = 2
        private const val ACTION_CANCEL = "com.sahab.downloader.CANCEL_DOWNLOAD"
        private const val EXTRA_JOB_ID = "jobId"
        private val executor = Executors.newSingleThreadExecutor()

        @Volatile var active = false
            private set

        fun start(context: Context) {
            context.startForegroundService(Intent(context, DownloadService::class.java))
        }

        fun cancel(context: Context, id: Long) {
            if (!DownloadStore.get(context).cancelQueued(id) && active) context.startService(cancelIntent(context, id))
        }

        private fun cancelIntent(context: Context, id: Long) = Intent(context, DownloadService::class.java)
            .setAction(ACTION_CANCEL).putExtra(EXTRA_JOB_ID, id)
    }

    private enum class StopReason { CANCEL, PAUSE }

    private class Operation(val job: DownloadJob? = null, val playlist: SavedPlaylist? = null) {
        val thread: Thread = Thread.currentThread()
        val processId = "queue-${System.nanoTime()}"
        @Volatile var stopReason: StopReason? = null
        @Volatile var sourceConnection: HttpURLConnection? = null

        fun checkActive() {
            if (stopReason != null || Thread.currentThread().isInterrupted) throw InterruptedException()
        }
    }

    private val store by lazy { DownloadStore.get(this) }
    private val syncPlaylist by lazy { SyncPlaylist(store) }
    private val handler = Handler(Looper.getMainLooper())
    private val operationLock = Any()
    @Volatile private var operation: Operation? = null
    @Volatile private var stopping = false
    @Volatile private var runGeneration = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    private var latestStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (intent?.action == ACTION_CANCEL) {
            val id = intent.getLongExtra(EXTRA_JOB_ID, -1)
            synchronized(operationLock) {
                val current = operation
                if (current != null && current.job?.id == id) stopOperation(current, StopReason.CANCEL)
                else store.cancelQueued(id)
            }
            if (!active) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (active) return START_NOT_STICKY
        stopping = false
        val generation = ++runGeneration
        startForeground(FOREGROUND_ID, notification("Preparing download queue…", -1), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        active = true
        getSystemService(NotificationManager::class.java).cancel(SUMMARY_ID)
        val power = getSystemService(PowerManager::class.java)
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sahab:download").apply { acquire(6 * 60 * 60 * 1000L) }
        executor.execute { drainQueue(generation) }
        return START_NOT_STICKY
    }

    private fun drainQueue(generation: Long) {
        var completed = 0
        var failed = 0
        var lastSyncMessage: String? = null
        var queueFailed = false
        try {
            if (stopping || generation != runGeneration) return
            store.recoverInterrupted()
            store.importLegacy()
            while (!stopping && generation == runGeneration) {
                val current = claimWork(generation) ?: break
                try {
                    if (current.playlist != null) lastSyncMessage = syncPlaylist(current, current.playlist)
                    else when (download(current, checkNotNull(current.job))) {
                        DownloadState.COMPLETE -> completed++
                        DownloadState.FAILED -> failed++
                        else -> Unit
                    }
                } finally {
                    synchronized(operationLock) { operation = null }
                    Thread.interrupted()
                }
            }
        } catch (e: Exception) {
            queueFailed = true
            val message = "Queue paused · ${DownloadFailure.summary(DownloadFailure.details(e))}"
            notifyIfAllowed(SUMMARY_ID, notification(message, -1, ongoing = false))
        } finally {
            val summary = buildList {
                if (completed > 0) add("$completed saved for offline use")
                if (failed > 0) add("$failed failed")
            }.joinToString(" · ").ifBlank { lastSyncMessage.orEmpty() }
            handler.post {
                if (stopping || generation != runGeneration) return@post
                if (!queueFailed && store.hasPending()) executor.execute { drainQueue(generation) }
                else {
                    if (!queueFailed && summary.isNotBlank()) notifyIfAllowed(SUMMARY_ID, notification(summary, -1, ongoing = false))
                    finish()
                }
            }
        }
    }

    private fun claimWork(generation: Long): Operation? = synchronized(operationLock) {
        if (stopping || generation != runGeneration) return@synchronized null
        val work = store.takeSync()?.let { Operation(playlist = it) }
            ?: store.takeJob()?.let { Operation(job = it) }
        operation = work
        work
    }

    private fun syncPlaylist(work: Operation, playlist: SavedPlaylist): String {
        notifyIfAllowed(FOREGROUND_ID, notification("Checking ${playlist.title}…", -1))
        return try {
            work.checkActive()
            val selection = LinkedPlaylist(playlist.id, playlist.url, playlist.kind, playlist.height, playlist.audioQuality)
            syncPlaylist.execute(selection) { url ->
                val spotify = SpotifyLink.parse(url)
                val snapshot = if (spotify?.kind == SpotifyLinkKind.PLAYLIST) {
                    SpotifyCatalog.playlist(spotifyEntity(work, spotify))
                } else PlaylistExtractor.read(this, url, work.processId)
                work.checkActive()
                snapshot
            }.syncMessage()
        } catch (e: Exception) {
            if (work.stopReason != null) {
                store.pauseSync(playlist.id)
                return "Sync paused"
            }
            val message = "Sync failed · ${DownloadFailure.summary(DownloadFailure.details(e))}"
            store.failSync(playlist.id, message)
            message
        }
    }

    private fun download(work: Operation, job: DownloadJob): DownloadState {
        val staging = File(cacheDir, "queue-download-${job.id}")
        val sessionId = job.request.socialSessionId
        return try {
            work.checkActive()
            check(!staging.exists() || staging.deleteRecursively()) { "Could not clear interrupted download storage" }
            check(staging.mkdirs()) { "Could not prepare download storage" }
            val spotify = SpotifyLink.parse(job.request.url)
            val source = if (spotify == null) job else resolveSpotifyTrack(work, job, spotify)
            val file = if (sessionId == null) {
                downloadPublicSocial(work, source, staging) ?: downloadWithEngine(work, source, staging)
            } else {
                downloadWithSocialSession(work, job, staging, sessionId)
            }
            work.checkActive()
            report(work, source, "Saving to Downloads…", -1)
            publish(work, job, file, source.request.title.takeIf { spotify != null })
            DownloadState.COMPLETE
        } catch (e: Exception) {
            when (work.stopReason) {
                StopReason.CANCEL -> { store.cancelRunning(job.id); DownloadState.CANCELED }
                StopReason.PAUSE -> { store.pauseRunning(job.id); DownloadState.QUEUED }
                null -> {
                    if (sessionId != null) {
                        // The engine output may contain account or signed media URLs.
                        val details = if (e is SocialSessionUnavailable) e.message.orEmpty() else
                            "Open the original post in your browser to check access. You can import a fresh cookie file from Social and retry."
                        store.fail(job.id, "Download with browser session failed", details)
                    } else {
                        val details = DownloadFailure.details(e)
                        val socialIssue = if (DownloadLinks.isSocial(job.request.url)) DownloadFailure.socialIssue(details) else null
                        store.fail(job.id, socialIssue?.title ?: DownloadFailure.summary(details), details)
                    }
                    DownloadState.FAILED
                }
            }
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun spotifyEntity(work: Operation, link: SpotifyLink) =
        SpotifyCatalog.fetch(link, work::checkActive) { work.sourceConnection = it }.also { work.checkActive() }

    private fun resolveSpotifyTrack(work: Operation, job: DownloadJob, link: SpotifyLink): DownloadJob {
        require(link.kind == SpotifyLinkKind.TRACK && job.request.kind == MediaKind.AUDIO && job.request.socialSessionId == null) {
            "Use Spotify Download to save Spotify tracks as MP3."
        }
        report(work, job, "Reading Spotify track…", -1)
        val track = SpotifyCatalog.track(spotifyEntity(work, link))
        val titledJob = job.copy(request = job.request.copy(title = track.displayTitle))
        report(work, titledJob, "Finding a YouTube match…", -1, title = track.displayTitle)
        val url = SpotifyAudioSource.resolve(this, track, work.processId, work::checkActive)
        return titledJob.copy(request = titledJob.request.copy(url = url))
    }

    private fun downloadWithSocialSession(work: Operation, job: DownloadJob, staging: File, sessionId: String): File {
        val platform = SocialCookiePlatform.forUrl(job.request.url)
            ?: throw SocialSessionUnavailable("Choose a supported HTTPS social video link to use a browser session.")
        report(work, job, "Preparing ${platform.label} browser session…", -1)
        return SocialCookies(this).withSessionFile(platform, sessionId) { cookieFile ->
            downloadUsingEngine(work, job, staging, cookieFile = cookieFile)
        }
    }

    private fun downloadPublicSocial(work: Operation, job: DownloadJob, staging: File): File? {
        if (!PublicSocialVideo.supports(job.request)) return null
        report(work, job, "Checking public reel…", -1)
        var lastUpdate = 0L
        return PublicSocialVideo.download(job.request.url, staging, work::checkActive, { work.sourceConnection = it }) { progress ->
            val now = SystemClock.elapsedRealtime()
            if (now - lastUpdate > 800) {
                lastUpdate = now
                report(work, job, "Downloading social video…", progress)
            }
        }
    }

    private fun downloadWithEngine(work: Operation, job: DownloadJob, staging: File): File {
        try {
            return downloadUsingEngine(work, job, staging)
        } catch (first: Exception) {
            work.checkActive()
            if (job.request.kind != MediaKind.VIDEO || !DownloadLinks.isTwitterPost(job.request.url) ||
                !DownloadFailure.canTryPublicTwitter(DownloadFailure.details(first))) throw first
            val alternate = File(staging, "public-x")
            if (!alternate.mkdir()) throw first
            report(work, job, "Trying the public X video source…", -1)
            return try {
                downloadUsingEngine(work, job, alternate, publicTwitter = true)
            } catch (_: Exception) {
                work.checkActive()
                throw first
            }
        }
    }

    private fun downloadUsingEngine(
        work: Operation,
        job: DownloadJob,
        staging: File,
        publicTwitter: Boolean = false,
        cookieFile: File? = null,
    ): File {
        val outputPaths = File(staging, "output-paths.txt")
        if (!publicTwitter && cookieFile == null) report(work, job, "Preparing download engine…", -1)
        val lastAttempt = if (publicTwitter || cookieFile != null) 0 else 1
        for (attempt in 0..lastAttempt) {
            try {
                if (outputPaths.exists()) check(outputPaths.delete()) { "Could not clear the previous extraction result" }
                extract(work, job, staging, outputPaths, recovery = attempt > 0, publicTwitter = publicTwitter, cookieFile = cookieFile)
                break
            } catch (e: Exception) {
                work.checkActive()
                if (attempt == lastAttempt) throw e
                val details = DownloadFailure.details(e)
                val socialIssue = if (DownloadLinks.isSocial(job.request.url)) DownloadFailure.socialIssue(details) else null
                if (socialIssue != null || !NetworkFailure.canRetry(details)) throw e
                report(work, job, "Connection interrupted. Refreshing media links and retrying with IPv4…", -1)
                Thread.sleep(2000)
            }
        }
        val extension = if (job.request.kind == MediaKind.AUDIO) "mp3" else "mp4"
        val directory = staging.canonicalFile
        return outputPaths.takeIf { it.isFile }?.useLines { lines ->
            lines.map { File(it).canonicalFile }.firstOrNull {
                it.parentFile == directory && it.isFile && it.length() > 0 && it.extension.equals(extension, ignoreCase = true)
            }
        } ?: error("The source did not produce a $extension file")
    }

    private fun extract(
        work: Operation,
        job: DownloadJob,
        staging: File,
        outputPaths: File,
        recovery: Boolean,
        publicTwitter: Boolean,
        cookieFile: File?,
    ) = Engine.run(this) {
        work.checkActive()
        val media = job.request
        val link = Engine.link(media.url) ?: error("Enter a valid http or https link")
        val request = Engine.request(this, link, recovery = recovery, cookieFile = cookieFile).apply {
            if (publicTwitter) addOption("--extractor-args", "twitter:api=syndication")
            addOption("--no-mtime")
            addOption("--restrict-filenames")
            addOption("--progress")
            addCommands(listOf("--print-to-file", "after_move:filepath", outputPaths.absolutePath))
            addOption("-o", "${staging.absolutePath}/%(title).100s [%(id)s].%(ext)s")
            if (media.kind == MediaKind.AUDIO) {
                addOption("-f", "bestaudio/best")
                addOption("-x")
                addOption("--audio-format", "mp3")
                addOption("--audio-quality", media.audioQuality)
            } else {
                addOption("-f", DownloadSettings.videoFormat(media.height))
                addOption("--merge-output-format", "mp4")
                addOption("--remux-video", "mp4")
            }
        }
        var lastUpdate = 0L
        YoutubeDL.getInstance().execute(request, work.processId) { percent, _, _ ->
            val now = SystemClock.elapsedRealtime()
            if (work.stopReason == null && operation === work && now - lastUpdate > 800) {
                lastUpdate = now
                val progress = percent.toInt().coerceIn(0, 100)
                report(work, job, "Downloading / processing · $progress%", progress)
            }
        }
    }

    private fun publish(work: Operation, job: DownloadJob, file: File, resolvedTitle: String?) {
        val mime = checkNotNull(downloadMime(file.name))
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/Tellawy downloader")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Could not create the file in Downloads")
        try {
            check(store.stagePublishedFile(job.id, uri, mime)) { "Could not record the download file" }
            val output = contentResolver.openOutputStream(uri) ?: error("Could not open the download file")
            output.use { sink ->
                file.inputStream().buffered().use { source ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        work.checkActive()
                        val count = source.read(buffer)
                        if (count < 0) break
                        sink.write(buffer, 0, count)
                    }
                }
            }
            work.checkActive()
            val visible = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            check(contentResolver.update(uri, visible, null, null) > 0) { "Could not finish saving the download" }
            val title = resolvedTitle ?: downloadTitle(file.name).takeIf { job.request.title.isBlank() || job.request.title == "New download" }
            check(store.complete(job.id, title, uri, mime)) { "Could not finish recording the download" }
        } catch (e: Exception) {
            runCatching { contentResolver.delete(uri, null, null) }
            throw e
        }
    }

    private fun report(work: Operation, job: DownloadJob, message: String, percent: Int, title: String? = null) {
        if (work.stopReason != null || operation !== work) return
        store.report(job.id, message, percent, title)
        notifyIfAllowed(FOREGROUND_ID, notification("${job.request.title} · $message", percent, job.id))
    }

    private fun notifyIfAllowed(id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            getSystemService(NotificationManager::class.java).notify(id, notification)
        }
    }

    private fun notification(message: String, percent: Int, jobId: Long? = null, ongoing: Boolean = true): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Tellawy downloader")
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .apply {
                if (ongoing) setProgress(100, percent.coerceAtLeast(0), percent < 0)
                if (jobId != null) {
                    val intent = cancelIntent(this@DownloadService, jobId).setData(Uri.parse("tellawy://cancel/$jobId"))
                    val cancel = PendingIntent.getService(this@DownloadService, 0, intent, PendingIntent.FLAG_IMMUTABLE)
                    addAction(Notification.Action.Builder(null, "Cancel", cancel).build())
                }
            }.build()
    }

    // Also interrupt a request that is still waiting for Engine or has just started its process.
    private fun stopOperation(current: Operation, reason: StopReason) {
        if (current.stopReason != null) return
        current.stopReason = reason
        Thread({
            runCatching { current.sourceConnection?.disconnect() }
            runCatching { YoutubeDL.getInstance().destroyProcessById(current.processId) }
            synchronized(operationLock) { if (operation === current) current.thread.interrupt() }
        }, "download-stop").start()
    }

    private fun finish() {
        if (wakeLock?.isHeld == true) wakeLock?.release()
        active = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(latestStartId)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopping = true
        synchronized(operationLock) { operation?.let { stopOperation(it, StopReason.PAUSE) } }
        notifyIfAllowed(SUMMARY_ID, notification("Android paused the queue. Open Tellawy to resume.", -1, ongoing = false))
        finish()
    }

    override fun onDestroy() {
        stopping = true
        synchronized(operationLock) { operation?.let { stopOperation(it, StopReason.PAUSE) } }
        if (wakeLock?.isHeld == true) wakeLock?.release()
        active = false
        super.onDestroy()
    }
}
