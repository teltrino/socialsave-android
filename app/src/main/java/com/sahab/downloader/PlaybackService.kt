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
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast

data class AudioPlaybackState(
    val jobId: Long,
    val title: String,
    val playing: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val preparing: Boolean,
    val hasNext: Boolean,
    val hasPrevious: Boolean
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
        private const val IDLE_LIMIT_MS = 10 * 60_000L

        @Volatile
        var state: AudioPlaybackState? = null
            private set

        fun play(context: Context, jobs: List<DownloadJob>, startId: Long) {
            val ids = jobs.asSequence()
                .filter { it.state == DownloadState.COMPLETE && it.request.kind == MediaKind.AUDIO && it.uri != null }
                .map { it.id }
                .distinct()
                .toList()
            if (ids.isEmpty()) return
            val intent = Intent(context, PlaybackService::class.java).setAction(PLAY_SELECTION)
                .putExtra("jobs", ids.toLongArray())
                .putExtra("start", startId)
            context.startForegroundService(intent)
        }

        fun toggle(context: Context) = command(context, TOGGLE)
        fun next(context: Context) = command(context, NEXT)
        fun previous(context: Context) = command(context, PREVIOUS)
        fun stop(context: Context) = command(context, STOP)
        fun seek(context: Context, positionMs: Long) = command(context, SEEK, positionMs)

        private fun command(context: Context, action: String, positionMs: Long = 0) {
            if (state == null) return
            context.startService(Intent(context, PlaybackService::class.java).setAction(action)
                .putExtra("position", positionMs))
        }
    }

    private data class Track(val id: Long, val title: String, val uri: Uri)

    private val handler = Handler(Looper.getMainLooper())
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private lateinit var session: MediaSession
    private lateinit var audioManager: AudioManager
    private lateinit var focusRequest: AudioFocusRequest
    private var requestedFocus = false
    private var hasFocus = false
    private var tracks: List<Track> = emptyList()
    private var index = -1
    private var player: MediaPlayer? = null
    private var prepared = false
    private var wantsPlayback = false
    private var foreground = false

    private val stopIfIdle = Runnable { if (!isPlaying()) finishSession() }
    private val tick = object : Runnable {
        override fun run() {
            updateState()
            if (isPlaying()) handler.postDelayed(this, 750)
        }
    }

    private val noisyAudio = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) setPlaying(false)
        }
    }

    override fun onCreate() {
        super.onCreate()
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
            PLAY_SELECTION -> startSelection(intent)
            PLAY -> setPlaying(true)
            PAUSE -> setPlaying(false)
            TOGGLE -> setPlaying(!isPlaying() && (prepared || !wantsPlayback))
            NEXT -> move(1)
            PREVIOUS -> move(-1)
            SEEK -> seekTo(intent.getLongExtra("position", 0))
            STOP -> finishSession()
        }
        if (!foreground) stopSelfResult(startId)
        return START_NOT_STICKY
    }

    private fun startSelection(intent: Intent) {
        if (!foreground) {
            session.isActive = true
            startForeground(NOTIFICATION_ID, notification(null), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            foreground = true
        }
        val available = DownloadStore.get(this).playableAudioJobs().associateBy { it.id }
        val requested = intent.getLongArrayExtra("jobs") ?: LongArray(0)
        tracks = requested.asSequence().mapNotNull { id ->
            val job = available[id] ?: return@mapNotNull null
            val file = job.uri?.let(Uri::parse)?.takeIf { it.scheme == "content" } ?: return@mapNotNull null
            Track(id, job.request.title, file)
        }.toList()
        val first = tracks.indexOfFirst { it.id == intent.getLongExtra("start", -1) }.coerceAtLeast(0)
        wantsPlayback = true
        openTrack(first, 1)
    }

    private fun openTrack(initial: Int, direction: Int) {
        clearPlayer()
        handler.removeCallbacks(stopIfIdle)
        index = initial
        while (index in tracks.indices) {
            val track = tracks[index]
            val created = MediaPlayer()
            player = created
            try {
                created.setAudioAttributes(attributes)
                created.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK)
                created.setOnPreparedListener { source ->
                    if (player === source) {
                        prepared = true
                        if (wantsPlayback) requestPlayback()
                        publishPlayback()
                    }
                }
                created.setOnCompletionListener { source ->
                    if (player === source) {
                        if (index < tracks.lastIndex) openTrack(index + 1, 1)
                        else finishSession()
                    }
                }
                created.setOnSeekCompleteListener { source -> if (player === source) publishPlayback() }
                created.setOnErrorListener { source, _, _ ->
                    if (player === source) openTrack(index + direction, direction)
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
            index += direction
        }
        Toast.makeText(this, "No playable audio files at this position", Toast.LENGTH_SHORT).show()
        finishSession()
    }

    private fun move(direction: Int) {
        val next = index + direction
        if (next in tracks.indices) openTrack(next, direction)
    }

    private fun setPlaying(play: Boolean) {
        if (player == null) return
        wantsPlayback = play
        if (play) {
            if (prepared) requestPlayback()
        } else {
            if (isPlaying()) player?.pause()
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
            player?.start()
        } else if (!requestedFocus) {
            wantsPlayback = false
            Toast.makeText(this, "Audio is currently in use", Toast.LENGTH_SHORT).show()
        }
    }

    private fun onFocusChange(change: Int) {
        if (!requestedFocus) return
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasFocus = true
                if (prepared && wantsPlayback) player?.start()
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

    private fun seekTo(position: Long) {
        val source = player ?: return
        if (prepared) source.seekTo(position.coerceIn(0, source.duration.toLong().coerceAtLeast(0)), MediaPlayer.SEEK_CLOSEST)
    }

    private fun isPlaying(): Boolean = prepared && player?.isPlaying == true

    private fun updateState(): AudioPlaybackState? {
        val track = tracks.getOrNull(index) ?: return null
        val source = player ?: return null
        return AudioPlaybackState(
            jobId = track.id,
            title = track.title,
            playing = isPlaying(),
            positionMs = if (prepared) source.currentPosition.toLong() else 0,
            durationMs = if (prepared) source.duration.toLong().coerceAtLeast(0) else 0,
            preparing = !prepared,
            hasNext = index < tracks.lastIndex,
            hasPrevious = index > 0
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
            .setState(playerState, current.positionMs, if (current.playing) 1f else 0f)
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

    private fun clearPlayer() {
        val source = player
        player = null
        prepared = false
        source?.release()
    }

    private fun resetPlayback() {
        handler.removeCallbacks(tick)
        handler.removeCallbacks(stopIfIdle)
        wantsPlayback = false
        clearPlayer()
        abandonFocus()
        tracks = emptyList()
        index = -1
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
