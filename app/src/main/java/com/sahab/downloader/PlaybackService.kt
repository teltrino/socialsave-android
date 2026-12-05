package com.sahab.downloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast
import java.util.concurrent.atomic.AtomicReference

enum class AudioRepeatMode { OFF, ALL, ONE }

data class PlaybackQueueItem(val jobId: Long, val title: String)

data class AudioPlaybackState(
    val jobId: Long,
    val title: String,
    val playing: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val preparing: Boolean,
    val hasNext: Boolean,
    val hasPrevious: Boolean,
    val playlistId: Long?,
    val shuffle: Boolean,
    val repeatMode: AudioRepeatMode,
    val upNext: List<PlaybackQueueItem>,
    val speedPercent: Int = 100,
)

class PlaybackService : Service() {
    companion object {
        private const val CHANNEL = "offline_playback"
        private const val NOTIFICATION_ID = 210
        private const val PLAY_SELECTION = "playSelection"
        private const val PLAY = "play"
        private const val PAUSE = "pause"
        private const val TOGGLE = "toggle"
        private const val NEXT = "next"
        private const val PREVIOUS = "previous"
        private const val STOP = "stop"
        private const val SEEK = "seek"
        private const val SEEK_BY = "seekBy"
        private const val SKIP_TO = "skipTo"
        private const val TOGGLE_SHUFFLE = "toggleShuffle"
        private const val CYCLE_REPEAT = "cycleRepeat"
        private const val SET_SPEED = "setSpeed"
        private const val UPDATE_PLAYLIST = "updatePlaylist"
        private const val IDLE_LIMIT_MS = 10 * 60_000L

        private val pendingSelection = AtomicReference<Selection?>()
        private val pendingUpdate = AtomicReference<PlaylistUpdate?>()

        @Volatile
        var state: AudioPlaybackState? = null
            private set

        fun play(context: Context, jobs: List<DownloadJob>, startId: Long, playlistId: Long? = null) {
            val tracks = audioTracks(jobs)
            if (tracks.isEmpty()) return
            // Both components run in this process. The Intent stays small for large libraries.
            val selection = Selection(tracks, startId, playlistId)
            pendingSelection.set(selection)
            try {
                context.startForegroundService(Intent(context, PlaybackService::class.java).setAction(PLAY_SELECTION))
            } catch (error: RuntimeException) {
                pendingSelection.compareAndSet(selection, null)
                throw error
            }
        }

        fun toggle(context: Context) = command(context, TOGGLE)
        fun next(context: Context) = command(context, NEXT)
        fun previous(context: Context) = command(context, PREVIOUS)
        fun stop(context: Context) = command(context, STOP)
        fun pause(context: Context) = command(context, PAUSE)
        fun seek(context: Context, positionMs: Long) = command(context, SEEK, positionMs)
        fun seekBy(context: Context, deltaMs: Long) {
            val jobId = state?.jobId ?: return
            command(context, SEEK_BY, deltaMs, jobId)
        }
        fun skipTo(context: Context, jobId: Long) = command(context, SKIP_TO, jobId)
        fun toggleShuffle(context: Context) = command(context, TOGGLE_SHUFFLE)
        fun cycleRepeat(context: Context) = command(context, CYCLE_REPEAT)
        fun setSpeed(context: Context, percent: Int) = command(context, SET_SPEED, percent.toLong())

        fun updatePlaylistOrder(context: Context, playlistId: Long, jobs: List<DownloadJob>) {
            if (state?.playlistId != playlistId) return
            val update = PlaylistUpdate(playlistId, audioTracks(jobs))
            pendingUpdate.set(update)
            try {
                command(context, UPDATE_PLAYLIST)
            } catch (error: RuntimeException) {
                pendingUpdate.compareAndSet(update, null)
                throw error
            }
        }

        private fun command(context: Context, action: String, value: Long = 0, expectedJobId: Long? = null) {
            if (state == null) return
            context.startService(Intent(context, PlaybackService::class.java).setAction(action)
                .putExtra("value", value).apply { expectedJobId?.let { putExtra("job", it) } })
        }

        private fun audioTracks(jobs: List<DownloadJob>): List<Track> = jobs.asSequence()
            .filter { it.state == DownloadState.COMPLETE && it.request.kind == MediaKind.AUDIO }
            .mapNotNull { job ->
                val uri = job.uri?.let(Uri::parse)?.takeIf { it.scheme == "content" } ?: return@mapNotNull null
                Track(job.id, job.request.title.ifBlank { "Saved audio" }, uri)
            }
            .distinctBy(Track::id)
            .toList()
    }

    private data class Track(val id: Long, val title: String, val uri: Uri)
    private data class Selection(val tracks: List<Track>, val startId: Long, val playlistId: Long?)
    private data class PlaylistUpdate(val playlistId: Long, val tracks: List<Track>)

    private val handler = Handler(Looper.getMainLooper())
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private lateinit var session: MediaSession
    private lateinit var audioManager: AudioManager
    private lateinit var focusRequest: AudioFocusRequest
    private val settings by lazy { getSharedPreferences(CHANNEL, MODE_PRIVATE) }
    private val bookmarks by lazy { PlaybackBookmarks(this) }
    private val order = AudioPlaybackOrder()
    private var requestedFocus = false
    private var hasFocus = false
    private var tracks = emptyMap<Long, Track>()
    private var playlistId: Long? = null
    private var repeatMode = AudioRepeatMode.OFF
    private var speedPercent = 100
    private var appliedSpeed = 100
    private val repeatAll get() = repeatMode == AudioRepeatMode.ALL
    private var player: MediaPlayer? = null
    private var playerJobId: Long? = null
    private var playerCompleted = false
    private var lastCheckpoint = 0L
    private var prepared = false
    private var wantsPlayback = false
    private var foreground = false

    private val stopIfIdle = Runnable { if (!isPlaying()) finishSession() }
    private val tick = object : Runnable {
        override fun run() {
            val current = state ?: return
            val source = player ?: return
            if (!prepared) return
            val playing = isPlaying()
            state = current.copy(playing = playing, positionMs = source.currentPosition.toLong())
            if (playing && android.os.SystemClock.elapsedRealtime() - lastCheckpoint >= 5_000) rememberPosition()
            if (playing) handler.postDelayed(this, 750)
        }
    }

    private val noisyAudio = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) setPlaying(false)
        }
    }

    override fun onCreate() {
        super.onCreate()
        speedPercent = settings.getInt("speed", 100).takeIf { it in playbackRates } ?: 100
        val savedRepeat = settings.getString("repeat", null)
        repeatMode = AudioRepeatMode.entries.firstOrNull { it.name == savedRepeat } ?: AudioRepeatMode.OFF
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "Offline playback", NotificationManager.IMPORTANCE_LOW)
        )
        audioManager = getSystemService(AudioManager::class.java)
        focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener({ change -> onFocusChange(change) }, handler)
            .build()
        session = MediaSession(this, "Tellawy offline playback").apply {
            setPlaybackToLocal(attributes)
            setSessionActivity(openApp())
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = setPlaying(true)
                override fun onPause() = setPlaying(false)
                override fun onSkipToNext() = move(1)
                override fun onSkipToPrevious() = move(-1)
                override fun onSeekTo(pos: Long) = seekTo(pos)
                override fun onStop() = finishSession()
            }, handler)
        }
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(noisyAudio, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(noisyAudio, filter)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            PLAY_SELECTION -> {
                ensureForeground()
                val selection = pendingSelection.getAndSet(null)
                if (selection != null) startSelection(selection)
                else if (state == null) finishSession()
            }
            PLAY -> setPlaying(true)
            PAUSE -> setPlaying(false)
            TOGGLE -> setPlaying(!isPlaying() && (prepared || !wantsPlayback))
            NEXT -> move(1)
            PREVIOUS -> move(-1)
            SEEK -> seekTo(intent.getLongExtra("value", 0))
            SEEK_BY -> if (intent.getLongExtra("job", -1) == order.currentId) {
                seekTo(intent.getLongExtra("value", 0), relative = true)
            }
            SKIP_TO -> skipTo(intent.getLongExtra("value", 0))
            TOGGLE_SHUFFLE -> toggleShuffle()
            CYCLE_REPEAT -> cycleRepeat()
            SET_SPEED -> setSpeed(intent.getLongExtra("value", 100).toInt())
            UPDATE_PLAYLIST -> pendingUpdate.getAndSet(null)?.let(::updatePlaylist)
            STOP -> finishSession()
        }
        if (!foreground) stopSelfResult(startId)
        return START_NOT_STICKY
    }

    private fun ensureForeground() {
        if (foreground) return
        session.isActive = true
        startForeground(NOTIFICATION_ID, notification(null), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        foreground = true
    }

    private fun startSelection(selection: Selection) {
        playlistId = selection.playlistId
        tracks = selection.tracks.associateBy(Track::id)
        order.start(tracks.keys.toList(), selection.startId, settings.getBoolean("shuffle", false))
        wantsPlayback = true
        openTrack(requireNotNull(order.currentId), 1, resume = true)
    }

    private fun openTrack(firstId: Long, direction: Int, attempted: MutableSet<Long> = mutableSetOf(), resume: Boolean = false) {
        clearPlayer()
        handler.removeCallbacks(stopIfIdle)
        var candidate: Long? = firstId
        while (candidate != null) {
            val id = candidate
            attempted += id
            order.select(id)
            val track = tracks.getValue(id)
            val created = MediaPlayer()
            player = created
            playerJobId = id
            playerCompleted = false
            lastCheckpoint = android.os.SystemClock.elapsedRealtime()
            try {
                created.setAudioAttributes(attributes)
                created.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK)
                created.setOnPreparedListener { source ->
                    if (player === source) {
                        prepared = true
                        if (resume && id == firstId) {
                            val checkpoint = bookmarks.position(id)
                            if (checkpoint in 1 until source.duration.toLong()) {
                                source.seekTo(checkpoint, MediaPlayer.SEEK_CLOSEST)
                            }
                        }
                        if (wantsPlayback) requestPlayback()
                        publishPlayback()
                    }
                }
                created.setOnCompletionListener { source ->
                    if (player === source) {
                        playerCompleted = true
                        bookmarks.finish(id)
                        advanceAfterCompletion()
                    }
                }
                created.setOnSeekCompleteListener { source ->
                    if (player === source) {
                        rememberPosition()
                        publishPlayback()
                    }
                }
                created.setOnErrorListener { source, _, _ ->
                    if (player === source) {
                        val follow = nextUntried(direction, attempted)
                        if (follow != null) openTrack(follow, direction, attempted)
                        else finishUnavailable()
                    }
                    true
                }
                created.setDataSource(this, track.uri)
                created.prepareAsync()
                publishPlayback()
                return
            } catch (_: IllegalArgumentException) {
                clearPlayer()
            } catch (_: java.io.IOException) {
                clearPlayer()
            } catch (_: SecurityException) {
                clearPlayer()
            }
            candidate = nextUntried(direction, attempted)
        }
        finishUnavailable()
    }

    private fun nextUntried(direction: Int, attempted: Set<Long>): Long? =
        order.following(direction, repeatAll).firstOrNull { it !in attempted }

    private fun finishUnavailable() {
        Toast.makeText(this, "No playable audio files at this position", Toast.LENGTH_SHORT).show()
        finishSession()
    }

    private fun move(direction: Int) {
        order.following(direction, repeatAll).firstOrNull()?.let { openTrack(it, direction) }
    }

    private fun skipTo(id: Long) {
        if (!order.following(1, repeatAll).contains(id)) return
        wantsPlayback = true
        openTrack(id, 1)
    }

    private fun advanceAfterCompletion() {
        if (!wantsPlayback) {
            publishPlayback()
            return
        }
        val next = order.following(1, repeatAll).firstOrNull()
        if (order.currentIsMember && (repeatMode == AudioRepeatMode.ONE || (repeatAll && next == null))) {
            // Starting a completed MediaPlayer replays it from the beginning.
            requestPlayback()
            publishPlayback()
        } else if (next != null) {
            openTrack(next, 1)
        } else {
            finishSession()
        }
    }

    private fun toggleShuffle() {
        if (order.currentId == null) return
        order.setShuffle(!order.shuffled)
        settings.edit().putBoolean("shuffle", order.shuffled).apply()
        publishPlayback()
    }

    private fun cycleRepeat() {
        repeatMode = when (repeatMode) {
            AudioRepeatMode.OFF -> AudioRepeatMode.ALL
            AudioRepeatMode.ALL -> AudioRepeatMode.ONE
            AudioRepeatMode.ONE -> AudioRepeatMode.OFF
        }
        settings.edit().putString("repeat", repeatMode.name).apply()
        publishPlayback()
    }

    private fun updatePlaylist(update: PlaylistUpdate) {
        if (playlistId != update.playlistId) return
        val active = tracks[order.currentId] ?: return
        val replacement = update.tracks.associateBy(Track::id)
        order.replace(replacement.keys.toList())
        tracks = if (active.id in replacement) replacement else replacement + (active.id to active)
        publishPlayback()
    }

    private fun setPlaying(play: Boolean) {
        if (player == null) return
        wantsPlayback = play
        if (play) {
            if (prepared) requestPlayback()
        } else {
            if (isPlaying()) player?.pause()
            rememberPosition()
            abandonFocus()
        }
        publishPlayback()
    }

    private fun requestPlayback() {
        if (!hasFocus && !requestedFocus) {
            hasFocus = audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            requestedFocus = hasFocus
        }
        if (hasFocus) {
            startAtCurrentSpeed()
            playerCompleted = false
        } else if (!requestedFocus) {
            wantsPlayback = false
            Toast.makeText(this, "Audio is currently in use", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startAtCurrentSpeed() {
        player?.start()
        applySpeed()
    }

    private fun setSpeed(percent: Int) {
        if (percent !in playbackRates || speedPercent == percent) return
        speedPercent = percent
        settings.edit().putInt("speed", speedPercent).apply()
        applySpeed()
        publishPlayback()
    }

    private fun applySpeed() {
        val source = player ?: return
        if (!isPlaying() || speedPercent == appliedSpeed) return
        try {
            source.playbackParams = PlaybackParams().setSpeed(speedPercent / 100f)
            appliedSpeed = speedPercent
        } catch (_: IllegalArgumentException) {
            speedPercent = appliedSpeed
            settings.edit().putInt("speed", speedPercent).apply()
            Toast.makeText(this, "This speed is unavailable for this file", Toast.LENGTH_SHORT).show()
        }
    }

    private fun onFocusChange(change: Int) {
        if (!requestedFocus) return
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasFocus = true
                if (prepared && wantsPlayback) startAtCurrentSpeed()
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                wantsPlayback = false
                if (isPlaying()) player?.pause()
                abandonFocus()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                hasFocus = false
                if (isPlaying()) player?.pause()
            }
        }
        publishPlayback()
    }

    private fun seekTo(position: Long, relative: Boolean = false) {
        val source = player ?: return
        if (!prepared) return
        val target = if (relative) source.currentPosition.toLong() + position else position
        source.seekTo(target.coerceIn(0, source.duration.toLong().coerceAtLeast(0)), MediaPlayer.SEEK_CLOSEST)
    }

    private fun isPlaying(): Boolean = prepared && player?.isPlaying == true

    private fun updateState(): AudioPlaybackState? {
        val track = tracks[order.currentId] ?: return null
        val source = player ?: return null
        val upcoming = order.following(1, repeatAll).map { id ->
            val queued = tracks.getValue(id)
            PlaybackQueueItem(queued.id, queued.title)
        }.toList()
        return AudioPlaybackState(
            jobId = track.id,
            title = track.title,
            playing = isPlaying(),
            positionMs = if (prepared) source.currentPosition.toLong() else 0,
            durationMs = if (prepared) source.duration.toLong().coerceAtLeast(0) else 0,
            preparing = !prepared,
            hasNext = upcoming.isNotEmpty(),
            hasPrevious = order.following(-1, repeatAll).any(),
            playlistId = playlistId,
            shuffle = order.shuffled,
            repeatMode = repeatMode,
            upNext = upcoming,
            speedPercent = speedPercent,
        ).also { state = it }
    }

    private fun publishPlayback() {
        val current = updateState() ?: return
        val playerState = when {
            current.preparing -> PlaybackState.STATE_BUFFERING
            current.playing -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_PAUSED
        }
        var actions = PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP
        if (current.durationMs > 0) actions = actions or PlaybackState.ACTION_SEEK_TO
        if (current.hasNext) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        if (current.hasPrevious) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, current.jobId.toString())
            .putString(MediaMetadata.METADATA_KEY_TITLE, current.title)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, current.durationMs)
            .build())
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(actions)
            .setState(playerState, current.positionMs, if (current.playing) current.speedPercent / 100f else 0f)
            .build())
        if (foreground) getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(current))
        handler.removeCallbacks(tick)
        handler.removeCallbacks(stopIfIdle)
        if (current.playing) handler.postDelayed(tick, 750)
        else handler.postDelayed(stopIfIdle, IDLE_LIMIT_MS)
    }

    private fun notification(current: AudioPlaybackState?): Notification {
        val style = Notification.MediaStyle().setMediaSession(session.sessionToken)
        val builder = Notification.Builder(this, CHANNEL)
            .setContentTitle(current?.title ?: "Offline playback")
            .setContentText(if (current?.preparing == true) "Opening audio file" else "Tellawy downloader")
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(openApp())
            .setOnlyAlertOnce(true)
            .setOngoing(current?.playing != false)
            .setDeleteIntent(action(STOP, 5))
        if (current != null) {
            if (current.hasPrevious) {
                builder.addAction(notificationAction(android.R.drawable.ic_media_previous, "Previous", PREVIOUS, 1))
            }
            val playing = current.playing
            val icon = if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
            val label = if (playing) "Pause" else "Play"
            builder.addAction(notificationAction(icon, label, if (playing) PAUSE else PLAY, 2))
            if (current.hasNext) {
                builder.addAction(notificationAction(android.R.drawable.ic_media_next, "Next", NEXT, 3))
            }
            val actionCount = 1 + (if (current.hasPrevious) 1 else 0) + (if (current.hasNext) 1 else 0)
            style.setShowActionsInCompactView(*IntArray(actionCount) { it })
        }
        return builder.setStyle(style).build()
    }

    private fun notificationAction(icon: Int, label: String, command: String, requestCode: Int): Notification.Action =
        Notification.Action.Builder(Icon.createWithResource(this, icon), label, action(command, requestCode)).build()

    private fun openApp(): PendingIntent = PendingIntent.getActivity(this, 6,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)

    private fun action(command: String, requestCode: Int): PendingIntent = PendingIntent.getService(this, requestCode,
        Intent(this, PlaybackService::class.java).setAction(command), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun abandonFocus() {
        if (requestedFocus) audioManager.abandonAudioFocusRequest(focusRequest)
        requestedFocus = false
        hasFocus = false
    }

    private fun rememberPosition() {
        val id = playerJobId ?: return
        val source = player ?: return
        if (!prepared || playerCompleted) return
        lastCheckpoint = android.os.SystemClock.elapsedRealtime()
        bookmarks.save(id, source.currentPosition.toLong())
    }

    private fun clearPlayer() {
        rememberPosition()
        val source = player
        player = null
        playerJobId = null
        prepared = false
        appliedSpeed = 100
        source?.release()
    }

    private fun resetPlayback() {
        handler.removeCallbacks(tick)
        handler.removeCallbacks(stopIfIdle)
        wantsPlayback = false
        clearPlayer()
        abandonFocus()
        tracks = emptyMap()
        order.clear()
        playlistId = null
        pendingUpdate.set(null)
        state = null
    }

    private fun finishSession() {
        resetPlayback()
        session.isActive = false
        if (foreground) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foreground = false
        }
        stopSelf()
    }

    override fun onDestroy() {
        resetPlayback()
        unregisterReceiver(noisyAudio)
        session.release()
        super.onDestroy()
    }
}
