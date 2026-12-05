package com.sahab.downloader

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.Toast
import java.util.Locale
import java.util.concurrent.Executors

class VideoActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private val bookmarks by lazy { PlaybackBookmarks(this) }
    private val subtitleReader = Executors.newSingleThreadExecutor()
    private lateinit var screen: VideoPlayerControls
    private lateinit var job: DownloadJob
    private var queue = emptyList<DownloadJob>()
    private var preparedPlayer: MediaPlayer? = null
    private var active = false
    private var resumed = false
    private var completed = false
    private var showingError = false
    private var position = 0
    private var shouldPlay = true
    private var rate = 100
    private var appliedRate = 100
    private var fullscreen = false
    private var fillVideo = false
    private var controlsVisible = true
    private var scrubbing = false
    private var checkpointTime = 0L
    private var subtitleUri: Uri? = null
    private var captionGeneration = 0
    private var captions = emptyList<VideoCaption>()
    private var embeddedCaption = ""
    private var embeddedSubtitle = -1

    private val hideControls = Runnable {
        if (!scrubbing && isPlaying()) showControls(false)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!active || !resumed || preparedPlayer == null) return
            renderPosition()
            val now = android.os.SystemClock.uptimeMillis()
            if (isPlaying() && now - checkpointTime >= 4_000) {
                checkpoint()
                checkpointTime = now
            }
            handler.postDelayed(this, 250)
        }
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = DownloadStore.get(this)
        val id = savedInstanceState?.getLong("job") ?: intent.getLongExtra("job_id", 0)
        val selected = store.savedJob(id)
        if (selected == null || selected.request.kind != MediaKind.VIDEO) {
            finish()
            return
        }
        job = selected
        val playlist = intent.getLongExtra("playlist_id", 0)
        val folder = intent.getLongExtra("folder_id", 0)
        queue = when {
            playlist > 0 -> store.playlistJobs(playlist)
            folder > 0 -> store.folderJobs(folder)
            else -> emptyList()
        }.filter { it.request.kind == MediaKind.VIDEO && it.state == DownloadState.COMPLETE && it.uri != null }
        position = savedInstanceState?.getInt("position") ?: savedPosition()
        shouldPlay = savedInstanceState?.getBoolean("autoPlay", true) ?: true
        completed = savedInstanceState?.getBoolean("completed") ?: false
        rate = savedInstanceState?.getInt("rate", 100)?.takeIf { it in playbackRates } ?: 100
        fullscreen = savedInstanceState?.getBoolean("fullscreen") ?: false
        fillVideo = savedInstanceState?.getBoolean("fillVideo") ?: false
        subtitleUri = savedInstanceState?.getString("subtitleUri")?.let(Uri::parse)

        screen = VideoPlayerControls(this)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        window.setDecorFitsSystemWindows(false)
        setContentView(screen.root)
        window.insetsController?.setSystemBarsAppearance(0,
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        bindControls()
        applyFullscreen()
        screen.setFillVideo(fillVideo)
        subtitleUri?.let { loadSubtitles(it) }
        runCatching { PlaybackService.pause(this) }
    }

    override fun onStart() {
        super.onStart()
        if (::screen.isInitialized && !showingError) {
            active = true
            openVideo()
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (!::screen.isInitialized || !active || preparedPlayer == null) return
        if (shouldPlay && !completed) startVideo()
        updateProgress()
    }

    override fun onPause() {
        resumed = false
        if (::screen.isInitialized && preparedPlayer != null) {
            checkpoint()
            runCatching { screen.video.pause() }
        }
        handler.removeCallbacks(tick)
        handler.removeCallbacks(hideControls)
        super.onPause()
    }

    override fun onStop() {
        active = false
        preparedPlayer = null
        if (::screen.isInitialized) runCatching { screen.video.stopPlayback() }
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        subtitleReader.shutdownNow()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (resumed) checkpoint()
        if (::job.isInitialized) outState.putLong("job", job.id)
        outState.putInt("position", position)
        outState.putBoolean("autoPlay", shouldPlay)
        outState.putBoolean("completed", completed)
        outState.putInt("rate", rate)
        outState.putBoolean("fullscreen", fullscreen)
        outState.putBoolean("fillVideo", fillVideo)
        outState.putString("subtitleUri", subtitleUri?.toString())
        super.onSaveInstanceState(outState)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (fullscreen) setFullscreen(false) else super.onBackPressed()
    }

    private fun bindControls() {
        screen.back.setOnClickListener { finish() }
        screen.touchSurface.setOnClickListener { showControls(!controlsVisible) }
        screen.toggle.setOnClickListener {
            if (isPlaying()) {
                shouldPlay = false
                runCatching { screen.video.pause() }
                checkpoint()
            } else if (preparedPlayer != null) {
                if (completed) seekTo(0)
                shouldPlay = true
                startVideo()
            }
            renderPosition()
            showControls(true)
        }
        screen.rewind.setOnClickListener { skip(-10_000) }
        screen.forward.setOnClickListener { skip(10_000) }
        screen.previous.setOnClickListener { queue.getOrNull(queueIndex() - 1)?.let(::selectVideo) }
        screen.next.setOnClickListener { queue.getOrNull(queueIndex() + 1)?.let(::selectVideo) }
        screen.fullscreen.setOnClickListener { setFullscreen(!fullscreen) }
        screen.options.setOnClickListener { showOptions() }
        screen.seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(seekBar: SeekBar) {
                scrubbing = true
                handler.removeCallbacks(hideControls)
            }

            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                if (scrubbing) renderPosition() else seekTo(progress)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                scrubbing = false
                seekTo(seekBar.progress)
                showControls(true)
            }
        })
        screen.video.setOnPreparedListener { media ->
            if (!active || showingError) return@setOnPreparedListener
            preparedPlayer = media
            appliedRate = 100
            embeddedSubtitle = -1
            media.setOnTimedTextListener { player, cue ->
                if (player == preparedPlayer) embeddedCaption = cue?.text.orEmpty().trim().take(2000)
            }
            screen.setLoading(false)
            if (position in 1 until duration()) runCatching { screen.video.seekTo(position) }
            if (resumed && shouldPlay && !completed) startVideo()
            updateProgress()
        }
        screen.video.setOnCompletionListener { media ->
            if (media != preparedPlayer || !active || showingError) return@setOnCompletionListener
            completed = true
            shouldPlay = false
            position = 0
            bookmarks.finish(job.id)
            renderPosition()
            showControls(true)
        }
        screen.video.setOnErrorListener { _, what, extra ->
            if (active) {
                Log.w("TellawyVideo", "Platform video error $what/$extra")
                showPlaybackError()
            }
            true
        }
    }


    private fun openVideo() {
        preparedPlayer = null
        scrubbing = false
        embeddedCaption = ""
        screen.setCaption("")
        screen.setLoading(true)
        screen.setVideo(job.request.title.ifBlank { "Saved video" }, queue.size, queueIndex())
        showControls(true)
        renderPosition()
        try {
            val uri = job.uri?.let(Uri::parse) ?: return showPlaybackError()
            screen.video.setVideoURI(uri)
        } catch (error: RuntimeException) {
            showPlaybackError(error)
        }
    }

    private fun selectVideo(item: DownloadJob) {
        if (item.id == job.id) return
        checkpoint()
        clearSubtitles()
        completed = false
        shouldPlay = true
        job = item
        position = savedPosition()
        openVideo()
    }

    private fun startVideo() {
        if (!resumed || preparedPlayer == null) return
        try {
            screen.video.start()
            applyRate()
        } catch (error: RuntimeException) {
            showPlaybackError(error)
        }
    }

    private fun updateProgress() {
        handler.removeCallbacks(tick)
        handler.post(tick)
        showControls(true)
    }

    private fun skip(delta: Int) {
        seekTo((currentPosition().toLong() + delta).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt())
        showControls(true)
    }

    private fun seekTo(target: Int) {
        val duration = duration()
        if (duration <= 0) return
        val targetPosition = target.coerceIn(0, duration)
        if (runCatching { screen.video.seekTo(targetPosition) }.isFailure) return
        completed = false
        embeddedCaption = ""
        position = targetPosition
        bookmarks.save(job.id, position.toLong())
        renderPosition(targetPosition)
    }

    private fun checkpoint() {
        if (preparedPlayer == null || completed || showingError) return
        position = currentPosition().coerceAtLeast(0)
        bookmarks.save(job.id, position.toLong())
    }

    private fun savedPosition() = bookmarks.position(job.id).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

    private fun currentPosition() = runCatching {
        if (preparedPlayer == null || completed) position else screen.video.currentPosition
    }.getOrDefault(position)

    private fun duration() = runCatching {
        if (preparedPlayer == null) 0 else screen.video.duration.coerceAtLeast(0)
    }.getOrDefault(0)

    private fun isPlaying() = preparedPlayer != null && runCatching { screen.video.isPlaying }.getOrDefault(false)

    private fun renderPosition(current: Int = currentPosition()) {
        val playing = isPlaying()
        screen.setTransport(preparedPlayer != null, playing, completed)
        screen.setPosition(current, duration(), scrubbing)
        val caption = if (subtitleUri == null) embeddedCaption else captions.lastOrNull {
            current.toLong() in it.start until it.end
        }?.text.orEmpty()
        screen.setCaption(if (completed || preparedPlayer == null) "" else caption)
    }

    private fun showControls(show: Boolean) {
        controlsVisible = show
        screen.showControls(show)
        handler.removeCallbacks(hideControls)
        if (show && isPlaying()) handler.postDelayed(hideControls, 5_000)
    }

    private fun setFullscreen(enabled: Boolean) {
        fullscreen = enabled
        applyFullscreen()
        showControls(true)
    }

    private fun applyFullscreen() {
        screen.setFullscreen(fullscreen)
        window.insetsController?.let { insets ->
            if (fullscreen) {
                insets.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                insets.hide(WindowInsets.Type.systemBars())
            } else {
                insets.show(WindowInsets.Type.systemBars())
            }
        }
    }

    private fun showOptions() {
        handler.removeCallbacks(hideControls)
        val tracks = runCatching { preparedPlayer?.trackInfo.orEmpty() }.getOrDefault(emptyArray())
        val audio = tracks.indices.filter { tracks[it].trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO }
        val text = tracks.indices.filter { tracks[it].trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT }
        val popup = PopupMenu(this, screen.options)
        val menu = popup.menu
        menu.add("Playback speed").setOnMenuItemClickListener {
            showChoices("Playback speed", playbackRates.map(::playbackRateLabel), playbackRates.indexOf(rate)) {
                rate = playbackRates[it]
                if (isPlaying()) applyRate()
            }
            true
        }
        menu.add("Video scaling").setOnMenuItemClickListener {
            showChoices("Video scaling", listOf("Fit", "Fill"), if (fillVideo) 1 else 0) {
                fillVideo = it == 1
                screen.setFillVideo(fillVideo)
            }
            true
        }
        menu.add("Subtitles").setOnMenuItemClickListener {
            val choices = listOf("Off", "Open SRT file…") + text.mapIndexed { index, track ->
                trackLabel(tracks[track], "Subtitle", index)
            }
            val selection = if (subtitleUri != null) 1 else text.indexOf(embeddedSubtitle).let { if (it == -1) 0 else it + 2 }
            showChoices("Subtitles", choices, selection) {
                when (it) {
                    0 -> clearSubtitles()
                    1 -> pickSubtitles()
                    else -> {
                        clearSubtitles()
                        if (selectTrack(text[it - 2])) embeddedSubtitle = text[it - 2]
                    }
                }
            }
            true
        }
        if (audio.size > 1) {
            menu.add("Audio track").setOnMenuItemClickListener {
                val selected = runCatching {
                    preparedPlayer?.getSelectedTrack(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) ?: -1
                }.getOrDefault(-1)
                showChoices("Audio track", audio.mapIndexed { index, track -> trackLabel(tracks[track], "Audio", index) },
                    audio.indexOf(selected)) { selectTrack(audio[it]) }
                true
            }
        }
        if (queue.size > 1) {
            menu.add("Video queue").setOnMenuItemClickListener {
                showChoices("Video queue", queue.map { it.request.title.ifBlank { "Saved video" } }, queueIndex()) {
                    selectVideo(queue[it])
                }
                true
            }
        }
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        menu.add(if (landscape) "Rotate to portrait" else "Rotate to landscape").setOnMenuItemClickListener {
            requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            true
        }
        menu.add("Open with…").setOnMenuItemClickListener { openExternally(); true }
        popup.setOnDismissListener { showControls(true) }
        popup.show()
    }

    private fun applyRate() {
        val media = preparedPlayer ?: return
        if (appliedRate == rate) return
        try {
            media.playbackParams = media.playbackParams.setSpeed(rate / 100f)
            appliedRate = rate
        } catch (_: RuntimeException) {
            rate = appliedRate
            message("This video does not support changing playback speed")
        }
    }

    private fun showChoices(title: String, choices: List<String>, selected: Int, action: (Int) -> Unit) {
        AlertDialog.Builder(this).setTitle(title)
            .setSingleChoiceItems(choices.toTypedArray(), selected) { dialog, index ->
                dialog.dismiss()
                action(index)
            }.setNegativeButton("Cancel", null).show()
    }

    private fun trackLabel(info: MediaPlayer.TrackInfo, kind: String, index: Int): String {
        val language = info.language.takeUnless { it.isBlank() || it == "und" }?.let {
            Locale.forLanguageTag(it).displayLanguage
        }
        val number = index + 1
        return if (language.isNullOrBlank()) "$kind $number" else "$kind $number · $language"
    }

    private fun selectTrack(index: Int): Boolean {
        val media = preparedPlayer ?: return false
        return try {
            media.selectTrack(index)
            true
        } catch (_: RuntimeException) {
            message("Could not switch to this track")
            false
        }
    }


    private fun pickSubtitles() {
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                OPEN_SUBTITLES,
            )
        } catch (_: ActivityNotFoundException) {
            message("This device has no file picker")
        }
    }

    @Deprecated("Uses the platform file picker without an additional dependency")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != OPEN_SUBTITLES || resultCode != RESULT_OK) return
        data?.data?.let { loadSubtitles(it) }
    }

    private fun loadSubtitles(uri: Uri) {
        val generation = ++captionGeneration
        subtitleReader.execute {
            val parsed = runCatching {
                contentResolver.openInputStream(uri)?.let(SubRip::read).orEmpty()
            }.getOrDefault(emptyList())
            handler.post {
                if (isDestroyed || generation != captionGeneration) return@post
                if (parsed.isEmpty()) {
                    if (subtitleUri == uri) clearSubtitles()
                    message("Could not read this subtitle file")
                    return@post
                }
                clearSubtitles()
                subtitleUri = uri
                captions = parsed
                renderPosition()
            }
        }
    }

    private fun clearSubtitles() {
        ++captionGeneration
        if (embeddedSubtitle >= 0) runCatching { preparedPlayer?.deselectTrack(embeddedSubtitle) }
        embeddedSubtitle = -1
        embeddedCaption = ""
        subtitleUri = null
        captions = emptyList()
        screen.setCaption("")
    }

    private fun queueIndex() = queue.indexOfFirst { it.id == job.id }

    private fun showPlaybackError(error: RuntimeException? = null) {
        if (showingError || isFinishing || isDestroyed) return
        if (error != null) Log.w("TellawyVideo", "Could not open the platform video player", error)
        showingError = true
        preparedPlayer = null
        handler.removeCallbacks(tick)
        screen.setLoading(false)
        screen.setTransport(false, false, false)
        showControls(true)
        AlertDialog.Builder(this).setTitle("Could not play this video")
            .setMessage("Try opening this file in another video player.")
            .setPositiveButton("Open with") { _, _ -> openExternally(); finish() }
            .setNegativeButton("Back") { _, _ -> finish() }
            .setOnCancelListener { finish() }.show()
    }

    private fun openExternally() {
        val uri = job.uri?.let(Uri::parse) ?: return
        val play = Intent(Intent.ACTION_VIEW).setDataAndType(uri, job.mimeType ?: "video/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(Intent.createChooser(play, "Play video with"))
        } catch (_: ActivityNotFoundException) {
            message("No other video player is available")
        }
    }

    private fun message(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val OPEN_SUBTITLES = 772
    }
}
