package com.sahab.downloader

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.sahab.downloader.core.playback.AudioRepeatMode
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

internal class NowPlayingPanel(
    private val activity: Activity,
    private val onEditPlaylistOrder: (Long) -> Unit,
) {
    private val displayTypeface by lazy { activity.resources.getFont(R.font.tellawy_display) }
    private val miniCover = PlayerCover(activity, 6)
    private val miniTitle = label("", 15f, TEXT, bold = true).singleLine()
    private val miniCaption = label("", 13f, MUTED)
    private val miniToggle = GlyphButton(PlayerGlyph.PLAY, TEXT, "Play") { perform { PlaybackService.toggle(activity) } }
    private lateinit var miniOpen: View
    private val miniProgress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = TIMELINE_STEPS
        progressTintList = ColorStateList.valueOf(ACCENT)
        progressBackgroundTintList = ColorStateList.valueOf(DARK_RULE)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    val miniView: View = FrameLayout(activity).apply {
        visibility = View.GONE
        setPadding(dp(12), dp(3), dp(12), dp(6))
        addView(FrameLayout(activity).apply {
            background = shape(DARK, 15)
            clipToOutline = true
            addView(horizontal().apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(7), dp(5), dp(5), dp(5))
                addView(horizontal().apply {
                    miniOpen = this
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(48)
                    background = ripple(Color.TRANSPARENT, 8)
                    isFocusable = true
                    contentDescription = "Open player"
                    setOnClickListener { showPlayer() }
                    addView(miniCover, LinearLayout.LayoutParams(dp(44), dp(44)))
                    addView(vertical().apply {
                        setPadding(dp(10), 0, dp(6), 0)
                        addView(miniTitle)
                        addView(miniCaption)
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(miniToggle.view, LinearLayout.LayoutParams(dp(48), dp(48)))
            }, FrameLayout.LayoutParams(-1, -2))
            addView(miniProgress, FrameLayout.LayoutParams(-1, dp(2), Gravity.BOTTOM))
        }, FrameLayout.LayoutParams(-1, -2))
    }

    private var player: PlayerViews? = null
    private var upNext: QueueViews? = null
    private var artworkWorker: ExecutorService? = null
    private var artworkTask: Future<*>? = null
    private var requestedArtworkId: Long? = null
    private var artwork: PlayerArtwork? = null

    fun refresh(keyboardVisible: Boolean) {
        val state = PlaybackService.state
        miniView.visibility = if (state != null && !keyboardVisible) View.VISIBLE else View.GONE
        if (state == null) {
            closePanels()
            return
        }

        miniTitle.setTextIfChanged(state.title)
        miniCaption.setTextIfChanged(stateCaption(state))
        val description = "${state.title}, ${stateCaption(state)}, open player"
        if (miniOpen.contentDescription != description) miniOpen.contentDescription = description
        miniProgress.progress = progressOf(state)
        miniCover.show(state.jobId, artworkFor(state)?.image)
        miniToggle.updatePlay(state, TEXT)
        player?.let { renderPlayer(it, state) }
        upNext?.let { renderQueue(it, state) }
    }

    fun dismiss() {
        closePanels()
        artworkTask?.cancel(true)
        artworkWorker?.shutdownNow()
        artworkWorker = null
    }

    private fun closePanels() {
        upNext?.dialog?.dismiss()
        player?.dialog?.dismiss()
    }

    @Suppress("DEPRECATION")
    private fun showPlayer() {
        val initial = PlaybackService.state ?: return
        if (player?.dialog?.isShowing == true) return
        val dialog = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
        val cover = PlayerCover(activity, 12)
        val title = label("", 37f, TEXT).apply {
            typeface = displayTypeface
            letterSpacing = -.015f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val subtitle = label("", 15f, MUTED)
        val elapsed = label("", 13f, MUTED)
        val duration = label("", 13f, MUTED).apply { gravity = Gravity.END }
        val backFive = seekStep("−5", "Back 5 seconds", -5_000)
        val forwardFive = seekStep("+5", "Forward 5 seconds", 5_000)
        val seek = SeekBar(activity).apply {
            max = TIMELINE_STEPS
            contentDescription = "Playback position"
            minimumHeight = dp(48)
            setPadding(dp(3), 0, dp(3), 0)
            thumbTintList = ColorStateList.valueOf(TEXT)
            progressTintList = ColorStateList.valueOf(ACCENT)
            progressBackgroundTintList = ColorStateList.valueOf(DARK_RULE)
            splitTrack = false
        }
        val shuffle = GlyphButton(PlayerGlyph.SHUFFLE, MUTED, "Shuffle off") {
            perform { PlaybackService.toggleShuffle(activity) }
        }
        val previous = GlyphButton(PlayerGlyph.PREVIOUS, TEXT, "Previous track") {
            perform { PlaybackService.previous(activity) }
        }
        val toggle = GlyphButton(PlayerGlyph.PLAY, DARK, "Play", background = ACCENT, glyphSize = 28) {
            perform { PlaybackService.toggle(activity) }
        }
        val next = GlyphButton(PlayerGlyph.NEXT, TEXT, "Next track") {
            perform { PlaybackService.next(activity) }
        }
        val repeat = GlyphButton(PlayerGlyph.REPEAT, MUTED, "Repeat off") {
            perform { PlaybackService.cycleRepeat(activity) }
        }
        val queueDetail = label("", 14f, MUTED).singleLine()
        val controls = PlayerViews(dialog, cover, title, subtitle, seek, elapsed, duration, backFive, forwardFive,
            shuffle, previous, toggle, next, repeat, queueDetail)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar) {
                controls.scrubbingJob = PlaybackService.state?.jobId
            }

            override fun onProgressChanged(bar: SeekBar, position: Int, fromUser: Boolean) {
                if (!fromUser) return
                val state = PlaybackService.state ?: return
                if (controls.scrubbingJob == null) seekTo(position, state.jobId)
                else if (state.jobId == controls.scrubbingJob) elapsed.setTextIfChanged(time(position * state.durationMs / TIMELINE_STEPS))
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                seekTo(bar.progress, controls.scrubbingJob)
                controls.scrubbingJob = null
            }
        })

        val density = activity.resources.configuration
        val artSize = minOf(density.screenWidthDp - 48, density.screenHeightDp / 2 - 90, 332).coerceAtLeast(128)
        val content = vertical().apply {
            setPadding(dp(24), dp(10), dp(24), dp(24))
            addView(cover, LinearLayout.LayoutParams(dp(artSize), dp(artSize)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            gap(24)
            addView(title, LinearLayout.LayoutParams(-1, -2))
            addView(subtitle, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            gap(8)
            addView(seek, LinearLayout.LayoutParams(-1, dp(48)))
            addView(horizontal().apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(3), 0, dp(3), 0)
                addView(elapsed, LinearLayout.LayoutParams(0, -2, 1f))
                addView(backFive, LinearLayout.LayoutParams(dp(48), dp(48)))
                addView(forwardFive, LinearLayout.LayoutParams(dp(48), dp(48)))
                addView(duration, LinearLayout.LayoutParams(0, -2, 1f))
            })
            gap(4)
            addView(horizontal().apply {
                gravity = Gravity.CENTER_VERTICAL
                listOf(shuffle, previous, toggle, next, repeat).forEachIndexed { index, control ->
                    if (index > 0) addView(View(activity), LinearLayout.LayoutParams(0, 0, 1f))
                    val dimension = if (control === toggle) 62 else 48
                    addView(control.view, LinearLayout.LayoutParams(dp(dimension), dp(dimension)))
                }
            }, LinearLayout.LayoutParams(-1, -2))
            gap(22)
            addView(queueLink(queueDetail), LinearLayout.LayoutParams(-1, -2))
        }
        val viewport = FrameLayout(activity)
        val scroll = ScrollView(activity).apply {
            clipToPadding = false
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(content)
        }
        viewport.addView(scroll, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER_HORIZONTAL))
        viewport.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val pixels = minOf(right - left, dp(520))
            if (pixels > 0 && scroll.layoutParams.width != pixels) {
                scroll.layoutParams = scroll.layoutParams.apply { width = pixels }
            }
        }

        val root = vertical().apply {
            setBackgroundColor(DARK)
            addView(playerHeader { dialog.dismiss() })
            addView(viewport, LinearLayout.LayoutParams(-1, 0, 1f))
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }
        dialog.setContentView(root, ViewGroup.LayoutParams(-1, -1))
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(DARK))
            setDecorFitsSystemWindows(false)
            addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            statusBarColor = Color.TRANSPARENT
            navigationBarColor = Color.TRANSPARENT
            isNavigationBarContrastEnforced = false
        }
        dialog.setOnDismissListener {
            if (player === controls) player = null
            upNext?.dialog?.dismiss()
        }
        player = controls
        renderPlayer(controls, initial)
        dialog.show()
        dialog.window?.apply {
            setLayout(-1, -1)
            insetsController?.setSystemBarsAppearance(
                0, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            )
        }
        root.requestApplyInsets()
    }

    private fun playerHeader(close: () -> Unit): View = horizontal().apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(2), dp(12), dp(3))
        val dismiss = GlyphButton(PlayerGlyph.DISMISS, TEXT, "Close player", tap = close)
        addView(dismiss.view, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(label("Now Playing", 18f, TEXT).apply {
            gravity = Gravity.CENTER
            typeface = displayTypeface
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val menu = GlyphButton(PlayerGlyph.MORE, TEXT, "Playback actions") { }
        menu.view.setOnClickListener { anchor ->
            PopupMenu(ContextThemeWrapper(activity, android.R.style.Theme_Material), anchor).apply {
                val speed = PlaybackService.state?.speedPercent ?: 100
                this.menu.add(0, 1, 0, "Playback speed · ${playbackRateLabel(speed)}")
                this.menu.add(0, 2, 1, "Stop playback")
                setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        1 -> AlertDialog.Builder(ContextThemeWrapper(activity, android.R.style.Theme_Material))
                            .setTitle("Playback speed")
                            .setSingleChoiceItems(playbackRates.map(::playbackRateLabel).toTypedArray(), playbackRates.indexOf(speed)) { dialog, index ->
                                dialog.dismiss()
                                perform { PlaybackService.setSpeed(activity, playbackRates[index]) }
                            }.setNegativeButton("Cancel", null).show()
                        2 -> perform { PlaybackService.stop(activity) }
                    }
                    true
                }
                show()
            }
        }
        addView(menu.view, LinearLayout.LayoutParams(dp(48), dp(48)))
    }

    private fun queueLink(detail: TextView): View = horizontal().apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(64)
        setPadding(dp(13), dp(8), dp(12), dp(8))
        background = ripple(PANEL, 14, DARK_RULE)
        isFocusable = true
        setOnClickListener { showUpNext() }
        addView(icon(PlayerGlyph.QUEUE, ACCENT, 22), LinearLayout.LayoutParams(dp(23), dp(23)))
        addView(vertical().apply {
            setPadding(dp(12), 0, dp(8), 0)
            addView(label("Up Next", 16f, TEXT, bold = true))
            addView(detail)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(icon(PlayerGlyph.CHEVRON, MUTED, 18), LinearLayout.LayoutParams(dp(18), dp(18)))
    }

    private fun renderPlayer(controls: PlayerViews, state: AudioPlaybackState) {
        requestArtwork(state.jobId)
        val localArt = artworkFor(state)
        controls.cover.show(state.jobId, localArt?.image)
        controls.title.setTextIfChanged(state.title)
        val info = if (state.preparing || !state.playing) stateCaption(state) else localArt?.artist
        controls.subtitle.visibility = if (info.isNullOrBlank()) View.GONE else View.VISIBLE
        controls.subtitle.setTextIfChanged(info.orEmpty())
        val canSeek = state.durationMs > 0 && !state.preparing
        controls.seek.isEnabled = canSeek
        controls.backFive.isEnabled = canSeek
        controls.forwardFive.isEnabled = canSeek
        controls.backFive.alpha = if (canSeek) 1f else 0.4f
        controls.forwardFive.alpha = controls.backFive.alpha
        if (controls.scrubbingJob == null) {
            controls.seek.progress = progressOf(state)
            controls.elapsed.setTextIfChanged(time(state.positionMs))
        }
        controls.duration.setTextIfChanged(time(state.durationMs))
        controls.toggle.updatePlay(state, DARK)
        controls.previous.setEnabled(state.hasPrevious)
        controls.next.setEnabled(state.hasNext)
        controls.shuffle.show(PlayerGlyph.SHUFFLE, if (state.shuffle) ACCENT else MUTED,
            if (state.shuffle) "Shuffle on" else "Shuffle off", selected = state.shuffle)
        val mode = state.repeatMode
        controls.repeat.show(
            if (mode == AudioRepeatMode.ONE) PlayerGlyph.REPEAT_ONE else PlayerGlyph.REPEAT,
            if (mode == AudioRepeatMode.OFF) MUTED else ACCENT,
            when (mode) {
                AudioRepeatMode.OFF -> "Repeat off"
                AudioRepeatMode.ALL -> "Repeat all"
                AudioRepeatMode.ONE -> "Repeat one"
            },
            selected = mode != AudioRepeatMode.OFF,
        )
        controls.queueDetail.setTextIfChanged(state.upNext.firstOrNull()?.title ?: "No upcoming tracks")
    }

    private fun showUpNext() {
        val initial = PlaybackService.state ?: return
        if (upNext?.dialog?.isShowing == true) return
        val dialog = Dialog(activity)
        val adapter = QueueAdapter()
        val rows = ListView(activity).apply {
            this.adapter = adapter
            divider = ColorDrawable(DARK_RULE)
            dividerHeight = dp(1)
            setOnItemClickListener { _, _, position, _ ->
                val track = adapter.getItem(position)
                perform { PlaybackService.skipTo(activity, track.jobId) }
                dialog.dismiss()
            }
        }
        val empty = label("No upcoming tracks", 15f, MUTED).apply { setPadding(dp(6), dp(18), dp(6), dp(16)) }
        val edit = label("Edit order", 15f, ACCENT, bold = true).apply {
            minimumHeight = dp(48)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
            background = ripple(Color.TRANSPARENT, 8)
            isFocusable = true
            setOnClickListener {
                PlaybackService.state?.playlistId?.let { id ->
                    dialog.dismiss()
                    player?.dialog?.dismiss()
                    onEditPlaylistOrder(id)
                }
            }
        }
        val close = GlyphButton(PlayerGlyph.DISMISS, TEXT, "Close Up Next") { dialog.dismiss() }
        val content = vertical().apply {
            background = shape(PANEL, 20, DARK_RULE)
            clipToOutline = true
            setPadding(dp(13), dp(5), dp(10), dp(11))
            addView(horizontal().apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(label("Up Next", 27f, TEXT).apply {
                    typeface = displayTypeface
                    setPadding(dp(5), 0, 0, 0)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(edit)
                addView(close.view, LinearLayout.LayoutParams(dp(48), dp(48)))
            })
            addView(empty)
            addView(rows, LinearLayout.LayoutParams(-1, dp(56)))
        }
        val view = QueueViews(dialog, adapter, rows, empty, edit)
        upNext = view
        renderQueue(view, initial)
        dialog.setContentView(content)
        dialog.setOnDismissListener { if (upNext === view) upNext = null }
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.58f)
        }
        dialog.show()
        val width = (activity.resources.configuration.screenWidthDp - 20).coerceIn(200, 520)
        dialog.window?.setLayout(dp(width), -2)
    }

    private fun renderQueue(view: QueueViews, state: AudioPlaybackState) {
        view.edit.visibility = if (state.playlistId == null) View.GONE else View.VISIBLE
        if (!view.adapter.submit(state.upNext)) return
        val hasTracks = state.upNext.isNotEmpty()
        view.empty.visibility = if (hasTracks) View.GONE else View.VISIBLE
        view.list.visibility = if (hasTracks) View.VISIBLE else View.GONE
        if (hasTracks) {
            val available = (activity.resources.configuration.screenHeightDp * .48f).toInt().coerceIn(90, 400)
            val height = dp(minOf(state.upNext.size.coerceAtMost(8) * 56, available))
            if (view.list.layoutParams.height != height) {
                view.list.layoutParams = view.list.layoutParams.apply { this.height = height }
            }
        }
    }

    private data class QueueViews(
        val dialog: Dialog, val adapter: QueueAdapter, val list: ListView, val empty: TextView, val edit: TextView,
    )

    private inner class QueueAdapter : BaseAdapter() {
        private var tracks: List<PlaybackQueueItem>? = null

        fun submit(values: List<PlaybackQueueItem>): Boolean {
            if (tracks == values) return false
            tracks = values
            notifyDataSetChanged()
            return true
        }

        override fun getCount() = tracks?.size ?: 0
        override fun getItem(position: Int) = requireNotNull(tracks)[position]
        override fun getItemId(position: Int) = getItem(position).jobId
        override fun hasStableIds() = true

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView as? TextView ?: label("", 16f, TEXT).apply {
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                minimumHeight = dp(55)
                setPadding(dp(7), dp(4), dp(7), dp(4))
            }
            row.text = getItem(position).title
            return row
        }
    }

    private fun requestArtwork(jobId: Long) {
        if (requestedArtworkId == jobId) return
        requestedArtworkId = jobId
        artwork = null
        artworkTask?.cancel(true)
        val worker = artworkWorker ?: Executors.newSingleThreadExecutor().also { artworkWorker = it }
        val context = activity.applicationContext
        artworkTask = worker.submit {
            val result = PlayerArtwork.read(context, jobId)
            activity.runOnUiThread {
                if (activity.isDestroyed || requestedArtworkId != jobId) return@runOnUiThread
                artwork = result
                val current = PlaybackService.state?.takeIf { it.jobId == jobId } ?: return@runOnUiThread
                miniCover.show(jobId, result?.image)
                player?.let { renderPlayer(it, current) }
            }
        }
    }

    private fun artworkFor(state: AudioPlaybackState) = artwork?.takeIf { requestedArtworkId == state.jobId }

    private fun seekTo(progress: Int, expectedJob: Long?) {
        val state = PlaybackService.state ?: return
        if (state.jobId == expectedJob && state.durationMs > 0) {
            perform { PlaybackService.seek(activity, state.durationMs * progress / TIMELINE_STEPS) }
        }
    }

    private fun progressOf(state: AudioPlaybackState): Int =
        if (state.durationMs > 0) (state.positionMs * TIMELINE_STEPS / state.durationMs).toInt().coerceIn(0, TIMELINE_STEPS) else 0

    private fun seekStep(value: String, name: String, delta: Long) = label(value, 15f, TEXT, bold = true).apply {
        gravity = Gravity.CENTER
        contentDescription = name
        tooltipText = name
        background = ripple(Color.TRANSPARENT, 12)
        isFocusable = true
        setOnClickListener { perform { PlaybackService.seekBy(activity, delta) } }
    }

    private fun stateCaption(state: AudioPlaybackState) = when {
        state.preparing -> "Preparing audio"
        state.playing -> "Playing offline"
        else -> "Paused"
    }

    private fun time(milliseconds: Long): String {
        val total = milliseconds.coerceAtLeast(0) / 1_000
        return if (total >= 3_600) String.format(Locale.US, "%d:%02d:%02d", total / 3_600, total / 60 % 60, total % 60)
        else String.format(Locale.US, "%d:%02d", total / 60, total % 60)
    }

    private fun perform(action: () -> Unit) {
        try {
            action()
        } catch (_: IllegalStateException) {
            Toast.makeText(activity, "Open the app to control playback.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(activity).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun TextView.singleLine() = apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun TextView.setTextIfChanged(value: String) {
        if (text != value) text = value
    }

    private fun horizontal() = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
    private fun vertical() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private fun LinearLayout.gap(spacing: Int) = addView(View(activity), LinearLayout.LayoutParams(1, dp(spacing)))

    private fun shape(color: Int, radius: Int, border: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (border != null) setStroke(dp(1), border)
    }

    private fun ripple(color: Int, radius: Int, border: Int? = null) =
        RippleDrawable(ColorStateList.valueOf(0x26F7F3EB), shape(color, radius, border), shape(Color.WHITE, radius))

    private fun icon(symbol: PlayerGlyph, color: Int, size: Int) = android.widget.ImageView(activity).apply {
        setImageDrawable(PlayerGlyphDrawable(symbol, color, dp(size)))
        scaleType = android.widget.ImageView.ScaleType.CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private inner class GlyphButton(
        symbol: PlayerGlyph, color: Int, description: String,
        background: Int = Color.TRANSPARENT, private val glyphSize: Int = 22, tap: () -> Unit,
    ) {
        private var shownSymbol: PlayerGlyph? = null
        private var shownColor: Int? = null
        val view = ImageButton(activity).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            setPadding(0, 0, 0, 0)
            this.background = ripple(background, 100)
            setOnClickListener { tap() }
        }

        init {
            show(symbol, color, description)
        }

        fun updatePlay(state: AudioPlaybackState, color: Int) {
            show(if (state.playing) PlayerGlyph.PAUSE else PlayerGlyph.PLAY, color, if (state.playing) "Pause" else "Play")
            setEnabled(!state.preparing)
        }

        fun setEnabled(enabled: Boolean) {
            if (view.isEnabled != enabled) {
                view.isEnabled = enabled
                view.alpha = if (enabled) 1f else .43f
            }
        }

        fun show(symbol: PlayerGlyph, color: Int, description: String, selected: Boolean = false) {
            if (shownSymbol != symbol || shownColor != color) {
                shownSymbol = symbol
                shownColor = color
                view.setImageDrawable(PlayerGlyphDrawable(symbol, color, dp(glyphSize)))
            }
            if (view.contentDescription != description) {
                view.contentDescription = description
                view.tooltipText = description
            }
            view.isSelected = selected
        }
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density + .5f).toInt()

    private data class PlayerViews(
        val dialog: Dialog, val cover: PlayerCover, val title: TextView, val subtitle: TextView,
        val seek: SeekBar, val elapsed: TextView, val duration: TextView, val backFive: View, val forwardFive: View,
        val shuffle: GlyphButton,
        val previous: GlyphButton, val toggle: GlyphButton, val next: GlyphButton, val repeat: GlyphButton,
        val queueDetail: TextView, var scrubbingJob: Long? = null,
    )

    private companion object {
        const val TIMELINE_STEPS = 1_000
        val DARK = 0xFF201C18.toInt()
        val PANEL = 0xFF2A241F.toInt()
        val DARK_RULE = 0xFF53453A.toInt()
        val TEXT = 0xFFF7F3EB.toInt()
        val ACCENT = 0xFFFF856D.toInt()
        val MUTED = 0xFFD1BDB0.toInt()
    }
}
