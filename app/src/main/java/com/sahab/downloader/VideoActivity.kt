package com.sahab.downloader

import android.app.Activity
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView

class VideoActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private val bookmarks by lazy { PlaybackBookmarks(this) }
    private lateinit var video: VideoView
    private lateinit var job: DownloadJob
    private var loaded = false
    private var completed = false
    private var position = 0
    private var autoPlay = true
    private val tick = object : Runnable {
        override fun run() {
            if (!loaded) return
            if (video.isPlaying) {
                completed = false
                checkpoint()
            }
            handler.postDelayed(this, 4_000)
        }
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val selected = DownloadStore.get(this).savedJob(intent.getLongExtra("job_id", 0))
        if (selected == null || selected.request.kind != MediaKind.VIDEO) {
            finish()
            return
        }
        job = selected
        position = savedInstanceState?.getInt("position") ?: bookmarks.position(job.id).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        autoPlay = savedInstanceState?.getBoolean("autoPlay", true) ?: true
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        window.decorView.systemUiVisibility = 0
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }
        window.setDecorFitsSystemWindows(false)
        root.setOnApplyWindowInsetsListener { view, insets ->
            val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(Button(this).apply {
            text = "‹"
            contentDescription = "Back to library"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(52), dp(48)))
        header.addView(TextView(this).apply {
            text = job.request.title.ifBlank { "Saved video" }
            textSize = 17f
            setTextColor(Color.WHITE)
            maxLines = 2
            setPadding(0, 0, dp(16), 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(header)
        val canvas = FrameLayout(this)
        video = VideoView(this).apply { keepScreenOn = true }
        canvas.addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        root.addView(canvas, LinearLayout.LayoutParams(-1, 0, 1f))
        val controls = MediaController(this).apply { setAnchorView(video) }
        video.setMediaController(controls)
        video.setOnPreparedListener { source ->
            loaded = true
            if (position in 1 until source.duration.coerceAtLeast(0)) video.seekTo(position)
            if (autoPlay) video.start() else controls.show(0)
            handler.removeCallbacks(tick)
            handler.postDelayed(tick, 4_000)
        }
        video.setOnCompletionListener {
            completed = true
            position = 0
            autoPlay = false
            bookmarks.finish(job.id)
            controls.show(0)
        }
        video.setOnErrorListener { _, _, _ ->
            loaded = false
            Toast.makeText(this, "Could not play this video", Toast.LENGTH_LONG).show()
            finish()
            true
        }
        setContentView(root)
        PlaybackService.pause(this)
    }

    override fun onStart() {
        super.onStart()
        if (::video.isInitialized) video.setVideoURI(Uri.parse(job.uri))
    }

    override fun onPause() {
        if (loaded) {
            autoPlay = video.isPlaying
            checkpoint()
            video.pause()
        }
        super.onPause()
    }

    override fun onStop() {
        handler.removeCallbacks(tick)
        if (::video.isInitialized) video.stopPlayback()
        loaded = false
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        checkpoint()
        outState.putInt("position", position)
        outState.putBoolean("autoPlay", autoPlay)
        super.onSaveInstanceState(outState)
    }

    private fun checkpoint() {
        if (!loaded || completed) return
        position = video.currentPosition.coerceAtLeast(0)
        bookmarks.save(job.id, position.toLong())
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
}
