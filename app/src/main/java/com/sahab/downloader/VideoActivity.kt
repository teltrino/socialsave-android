package com.sahab.downloader

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Log
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.Toast
import com.sahab.downloader.core.media.DownloadState
import com.sahab.downloader.core.media.MediaKind
import java.util.Locale
import java.util.concurrent.Executors

class VideoActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private val bookmarks by lazy { androidPlaybackBookmarks(this) }
    private val videoPreferences by lazy { getSharedPreferences("video_player", MODE_PRIVATE) }
    private val subtitleReader = Executors.newSingleThreadExecutor()
    private lateinit var screen: VideoPlayerControls
    private lateinit var gestures: VideoGestures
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
    private var sizing = VideoSizing.FIT
    private var locked = false
    private var controlsVisible = true
    private var scrubbing = false
    private var checkpointTime = 0L
    private var subtitleUri: Uri? = null
    private var captionGeneration = 0
    private var captions = emptyList<VideoCaption>()
    private var embeddedCaption = ""
    private var embeddedSubtitle = -1
    private var playerDialog: AlertDialog? = null

    private val hideControls = Runnable {
        if (!scrubbing && playerDialog?.isShowing != true && isPlaying()) showControls(false)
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
        sizing = savedInstanceState?.getString("videoSizing")?.let { saved -> VideoSizing.entries.find { it.name == saved } } ?: VideoSizing.FIT
        locked = savedInstanceState?.getBoolean("controlsLocked") ?: false
        subtitleUri = savedInstanceState?.getString("subtitleUri")?.let(Uri::parse)

        screen = VideoPlayerControls(this)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        window.setDecorFitsSystemWindows(false)
        setContentView(screen.root)
        volumeControlStream = AudioManager.STREAM_MUSIC
        savedInstanceState?.getFloat("videoBrightness", WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)?.let { value ->
            window.attributes = window.attributes.apply { screenBrightness = value }
        }
        window.insetsController?.setSystemBarsAppearance(0,
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        gestures = VideoGestures(this, window, screen.touchSurface, ::gestureSkip, screen::showFeedback)
        readGestureSettings()
        bindControls()
        applyFullscreen()
        screen.setSizing(sizing)
        setControlsLocked(locked)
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
        if (::screen.isInitialized) screen.hideFeedback()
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
        val openDialog = playerDialog
        playerDialog = null
        openDialog?.dismiss()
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
        outState.putString("videoSizing", sizing.name)
        outState.putBoolean("controlsLocked", locked)
        outState.putFloat("videoBrightness", window.attributes.screenBrightness)
        outState.putString("subtitleUri", subtitleUri?.toString())
        super.onSaveInstanceState(outState)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        when {
            locked -> setControlsLocked(false)
            fullscreen -> setFullscreen(false)
            else -> super.onBackPressed()
        }
    }

    private fun bindControls() {
        screen.back.setOnClickListener { finish() }
        screen.touchSurface.setOnClickListener { if (!locked) showControls(!controlsVisible) }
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
        screen.subtitles.setOnClickListener { showTracks() }
        screen.rotate.setOnClickListener { rotateVideo() }
        screen.sizing.setOnClickListener { chooseSizing() }
        screen.unlock.setOnClickListener { setControlsLocked(false) }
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
            screen.setSourceSize(media.videoWidth, media.videoHeight)
            media.setOnTimedTextListener { player, cue ->
                if (player == preparedPlayer) embeddedCaption = cue?.text.orEmpty().trim().take(2000)
            }
            screen.setLoading(false)
            if (!completed && (position > 0 || !shouldPlay)) {
                requestSeek(media, position.coerceIn(0, (duration() - 1).coerceAtLeast(0)))
            }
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
        screen.setSourceSize(0, 0)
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
        seekRelative(delta)
        showControls(true)
    }

    private fun gestureSkip(delta: Int) {
        if (duration() <= 0) return
        seekRelative(delta)
        screen.showFeedback(if (delta < 0) "−10 s" else "+10 s", delta < 0)
    }

    private fun seekRelative(delta: Int) {
        seekTo((currentPosition().toLong() + delta).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt())
    }

    private fun seekTo(target: Int) {
        val duration = duration()
        if (duration <= 0) return
        val targetPosition = target.coerceIn(0, duration)
        val player = preparedPlayer ?: return
        if (!requestSeek(player, targetPosition)) return
        completed = false
        embeddedCaption = ""
        position = targetPosition
        bookmarks.save(job.id, position.toLong())
        renderPosition(targetPosition)
    }

    private fun requestSeek(player: MediaPlayer, target: Int) =
        runCatching { player.seekTo(target.toLong(), MediaPlayer.SEEK_CLOSEST) }
            .recoverCatching { screen.video.seekTo(target) }.isSuccess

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
        controlsVisible = show && !locked
        screen.showControls(controlsVisible)
        handler.removeCallbacks(hideControls)
        if (controlsVisible && isPlaying()) handler.postDelayed(hideControls, 5_000)
    }

    private fun setControlsLocked(value: Boolean) {
        locked = value
        gestures.locked = value
        screen.hideFeedback()
        screen.setLocked(value)
        showControls(!value)
    }

    private fun setFullscreen(enabled: Boolean) {
        fullscreen = enabled
        applyFullscreen()
        showControls(true)
    }

    private fun applyFullscreen() {
        screen.setFullscreen(fullscreen)
        applySystemBars()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::screen.isInitialized) applySystemBars()
    }

    private fun applySystemBars() {
        window.insetsController?.let { insets ->
            insets.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insets.hide(WindowInsets.Type.statusBars())
            if (fullscreen) insets.hide(WindowInsets.Type.navigationBars())
            else insets.show(WindowInsets.Type.navigationBars())
        }
    }

    private fun showOptions() {
        handler.removeCallbacks(hideControls)
        val popup = PopupMenu(this, screen.options)
        val menu = popup.menu
        if (!screen.hasSkipButtons) {
            menu.add("Back 10 seconds").setEnabled(duration() > 0).setOnMenuItemClickListener { skip(-10_000); true }
            menu.add("Forward 10 seconds").setEnabled(duration() > 0).setOnMenuItemClickListener { skip(10_000); true }
        }
        menu.add("Playback speed").setOnMenuItemClickListener {
            showChoices("Playback speed", playbackRates.map(::playbackRateLabel), playbackRates.indexOf(rate)) {
                rate = playbackRates[it]
                if (isPlaying()) applyRate()
            }
            true
        }
        menu.add("Jump to time").setEnabled(duration() > 0).setOnMenuItemClickListener { showJumpToTime(); true }
        menu.add("Lock controls").setOnMenuItemClickListener { setControlsLocked(true); true }
        menu.add("Gesture settings").setOnMenuItemClickListener { showGestureSettings(); true }
        if (queue.size > 1) {
            if (!screen.hasQueueButtons) {
                queue.getOrNull(queueIndex() - 1)?.let { item ->
                    menu.add("Previous video").setOnMenuItemClickListener { selectVideo(item); true }
                }
                queue.getOrNull(queueIndex() + 1)?.let { item ->
                    menu.add("Next video").setOnMenuItemClickListener { selectVideo(item); true }
                }
            }
            menu.add("Video queue").setOnMenuItemClickListener {
                showChoices("Video queue", queue.map { it.request.title.ifBlank { "Saved video" } }, queueIndex()) {
                    selectVideo(queue[it])
                }
                true
            }
        }
        menu.add("Open with…").setOnMenuItemClickListener { openExternally(); true }
        popup.setOnDismissListener { showControls(true) }
        popup.show()
    }

    private fun chooseSizing() {
        showChoices("Video scaling", VideoSizing.entries.map { it.label }, sizing.ordinal) {
            sizing = VideoSizing.entries[it]
            screen.setSizing(sizing)
        }
    }

    private fun rotateVideo() {
        requestedOrientation = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    private fun showTracks() {
        val tracks = runCatching { preparedPlayer?.trackInfo.orEmpty() }.getOrDefault(emptyArray())
        val audio = tracks.indices.filter { tracks[it].trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO }
        if (audio.size < 2) {
            chooseSubtitles(tracks)
            return
        }
        showPlayerDialog(AlertDialog.Builder(this).setTitle("Audio and subtitles")
            .setItems(arrayOf("Subtitles", "Audio track")) { _, item ->
                if (item == 0) chooseSubtitles(tracks) else chooseAudioTrack(tracks, audio)
            }.setNegativeButton("Cancel", null).create())
    }

    private fun chooseSubtitles(tracks: Array<out MediaPlayer.TrackInfo>) {
        val text = tracks.indices.filter { tracks[it].trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT }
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
    }

    private fun chooseAudioTrack(tracks: Array<out MediaPlayer.TrackInfo>, audio: List<Int>) {
        val selected = runCatching {
            preparedPlayer?.getSelectedTrack(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) ?: -1
        }.getOrDefault(-1)
        showChoices("Audio track", audio.mapIndexed { index, track -> trackLabel(tracks[track], "Audio", index) },
            audio.indexOf(selected)) { selectTrack(audio[it]) }
    }

    private fun readGestureSettings() {
        gestures.doubleTapEnabled = videoPreferences.getBoolean("doubleTapSeek", true)
        gestures.swipesEnabled = videoPreferences.getBoolean("verticalGestures", true)
    }

    private fun showGestureSettings() {
        val values = booleanArrayOf(gestures.doubleTapEnabled, gestures.swipesEnabled)
        showPlayerDialog(AlertDialog.Builder(this).setTitle("Video gestures")
            .setMultiChoiceItems(arrayOf("Double-tap left or right to skip 10 seconds", "Swipe up or down for brightness and volume"),
                values) { _, item, enabled -> values[item] = enabled }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                videoPreferences.edit().putBoolean("doubleTapSeek", values[0]).putBoolean("verticalGestures", values[1]).apply()
                readGestureSettings()
            }.create())
    }

    private fun showJumpToTime() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = "e.g. 02:30"
            contentDescription = "Video time"
            setSingleLine(true)
        }
        val content = android.widget.FrameLayout(this).apply {
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, 0, padding, 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(this).setTitle("Jump to time").setView(content)
            .setNegativeButton("Cancel", null).setPositiveButton("Jump", null).create()
        showPlayerDialog(dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val target = videoTimeInputMillis(input.text.toString())
            if (target == null || target >= duration()) input.error = "Enter a time within the video"
            else {
                seekTo(target)
                dialog.dismiss()
            }
        }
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
        showPlayerDialog(AlertDialog.Builder(this).setTitle(title)
            .setSingleChoiceItems(choices.toTypedArray(), selected) { dialog, index ->
                dialog.dismiss()
                action(index)
            }.setNegativeButton("Cancel", null).create())
    }

    private fun showPlayerDialog(dialog: AlertDialog) {
        playerDialog = dialog
        handler.removeCallbacks(hideControls)
        dialog.setOnDismissListener {
            if (playerDialog === dialog) {
                playerDialog = null
                if (!isFinishing && !isDestroyed) showControls(true)
            }
        }
        dialog.show()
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
