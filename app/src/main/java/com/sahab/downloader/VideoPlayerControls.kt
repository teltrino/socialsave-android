package com.sahab.downloader

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.VideoView
import java.util.Locale

internal class VideoPlayerControls(private val context: Context) {
    val root = FrameLayout(context).apply { setBackgroundColor(Color.BLACK) }
    val video = VideoView(context)
    val touchSurface = View(context).apply {
        isFocusable = true
        contentDescription = "Show or hide video controls"
    }
    val back = icon(PlayerGlyph.CHEVRON, "Back to library").apply { rotation = 180f }
    val options = icon(PlayerGlyph.MORE, "Video options")
    val subtitles = icon(PlayerGlyph.SUBTITLES, "Audio and subtitles")
    val rotate = icon(PlayerGlyph.ROTATE, "Rotate video")
    val sizing = step("Fit", "Video scaling")
    val unlock = icon(PlayerGlyph.UNLOCK, "Unlock controls", INK).apply { visibility = View.GONE }
    val previous = icon(PlayerGlyph.PREVIOUS, "Previous video")
    val next = icon(PlayerGlyph.NEXT, "Next video")
    val rewind = step("−10", "Back 10 seconds")
    val forward = step("+10", "Forward 10 seconds")
    val toggle = icon(PlayerGlyph.PLAY, "Play video", ACCENT, INK)
    val fullscreen = icon(PlayerGlyph.DISMISS, "Fullscreen").apply { setImageResource(R.drawable.ic_video_fullscreen) }
    val hasSkipButtons get() = rewind.visibility == View.VISIBLE
    val hasQueueButtons get() = previous.visibility == View.VISIBLE
    val seek = SeekBar(context).apply {
        contentDescription = "Video position"
        progressTintList = ColorStateList.valueOf(ACCENT)
        progressBackgroundTintList = ColorStateList.valueOf(0x806D5851.toInt())
        thumbTintList = ColorStateList.valueOf(ACCENT)
    }

    private val title = label("", 18).apply {
        typeface = context.resources.getFont(R.font.tellawy_display)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(4), dp(4), dp(4), dp(4))
    }
    private val elapsed = label("0:00", 13, TEXT).apply { fontFeatureSettings = "tnum" }
    private val remaining = label("−0:00", 13, MUTED).apply { fontFeatureSettings = "tnum" }
    private val notice = label("", 16).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(14), dp(9), dp(14), dp(9))
        background = shape(INK, 16)
        visibility = View.GONE
    }
    private val hideNotice = Runnable { notice.visibility = View.GONE }
    private val header = row().apply {
        background = gradient(GradientDrawable.Orientation.TOP_BOTTOM)
        addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        addView(fullscreen, LinearLayout.LayoutParams(dp(48), dp(48)))
    }
    private val transport = row().apply {
        listOf(subtitles, rotate, previous, rewind, toggle, forward, next, sizing, options).forEach { button ->
            addView(button, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
    }
    private val panel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = shape(0xEA201C18.toInt(), 16).apply { setStroke(dp(1), 0x37FFF0E1) }
        clipChildren = false
        setPadding(dp(6), 0, dp(6), dp(4))
        addView(row().apply {
            setPadding(dp(6), 0, dp(6), 0)
            addView(elapsed)
            addView(seek, LinearLayout.LayoutParams(0, dp(48), 1f))
            addView(remaining)
        }, LinearLayout.LayoutParams(-1, dp(48)))
        addView(transport, LinearLayout.LayoutParams(-1, -2))
    }
    private val footer = FrameLayout(context).apply {
        addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL))
        addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val width = (right - left - paddingLeft - paddingRight).coerceIn(0, dp(460))
            if (width > 0 && panel.layoutParams.width != width) {
                panel.layoutParams = panel.layoutParams.apply { this.width = width }
                updateTransportVisibility()
            }
        }
    }
    private val caption = label("", 17).apply {
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(6), dp(12), dp(6))
        background = shape(0xD8000000.toInt(), 6)
        visibility = View.GONE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val captionPosition = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
    private val status = label("Opening video…", 16).apply { gravity = Gravity.CENTER }
    private val unlockPosition = FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END)
    private var bottomInset = 0
    private var leftInset = 0
    private var rightInset = 0
    private var scaling = VideoSizing.FIT
    private var sourceWidth = 0
    private var sourceHeight = 0
    private var locked = false
    private var queueSize = 0

    init {
        root.addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        root.addView(touchSurface, FrameLayout.LayoutParams(-1, -1))
        root.addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        root.addView(caption, captionPosition)
        root.addView(header, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        root.addView(footer, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        root.addView(notice, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        root.addView(unlock, unlockPosition)
        updateTransportVisibility()
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateVideoScale() }
        video.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateVideoScale() }
        footer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> positionCaption() }
        root.setOnApplyWindowInsetsListener { _, insets ->
            val safe = insets.getInsets(WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout())
            bottomInset = safe.bottom
            leftInset = safe.left
            rightInset = safe.right
            header.setPadding(safe.left + dp(8), safe.top + dp(5), safe.right + dp(8), dp(6))
            footer.setPadding(safe.left + dp(8), 0, safe.right + dp(8), safe.bottom + dp(6))
            unlockPosition.topMargin = safe.top + dp(10)
            unlockPosition.rightMargin = safe.right + dp(10)
            unlock.layoutParams = unlockPosition
            captionPosition.leftMargin = safe.left + dp(20)
            captionPosition.rightMargin = safe.right + dp(20)
            caption.layoutParams = captionPosition
            positionCaption()
            insets
        }
    }

    fun setVideo(title: String, queueSize: Int, queueIndex: Int) {
        this.title.text = title
        this.queueSize = queueSize
        updateTransportVisibility()
        previous.isEnabled = queueIndex > 0
        next.isEnabled = queueIndex >= 0 && queueIndex < queueSize - 1
        previous.alpha = if (previous.isEnabled) 1f else 0.4f
        next.alpha = if (next.isEnabled) 1f else 0.4f
    }

    private fun updateTransportVisibility() {
        val width = panel.layoutParams.width
        val skip = width >= dp(7 * 48 + 12)
        val queue = queueSize > 1 && width >= dp(9 * 48 + 12)
        rewind.visibility = if (skip) View.VISIBLE else View.GONE
        forward.visibility = rewind.visibility
        previous.visibility = if (queue) View.VISIBLE else View.GONE
        next.visibility = previous.visibility
    }

    fun setSourceSize(width: Int, height: Int) {
        sourceWidth = width
        sourceHeight = height
        updateVideoScale()
    }

    fun setFullscreen(active: Boolean) {
        fullscreen.setImageResource(if (active) R.drawable.ic_video_fullscreen_exit else R.drawable.ic_video_fullscreen)
        fullscreen.contentDescription = if (active) "Exit fullscreen" else "Fullscreen"
    }

    fun setSizing(mode: VideoSizing) {
        scaling = mode
        sizing.text = mode.shortLabel
        sizing.tooltipText = "Video scaling · ${mode.label}"
        updateVideoScale()
    }

    fun showControls(show: Boolean) {
        header.visibility = if (show && !locked) View.VISIBLE else View.GONE
        footer.visibility = header.visibility
        positionCaption()
    }

    fun setLocked(value: Boolean) {
        locked = value
        unlock.visibility = if (locked) View.VISIBLE else View.GONE
        showControls(!locked)
    }

    fun showFeedback(text: String, onLeft: Boolean? = null) {
        val gravity = Gravity.CENTER_VERTICAL or when (onLeft) {
            true -> Gravity.LEFT
            false -> Gravity.RIGHT
            null -> Gravity.CENTER_HORIZONTAL
        }
        val position = notice.layoutParams as FrameLayout.LayoutParams
        val left = leftInset + dp(16)
        val right = rightInset + dp(16)
        if (position.gravity != gravity || position.leftMargin != left || position.rightMargin != right) {
            position.gravity = gravity
            position.leftMargin = left
            position.rightMargin = right
            notice.layoutParams = position
        }
        if (notice.text.toString() != text) notice.text = text
        notice.visibility = View.VISIBLE
        notice.removeCallbacks(hideNotice)
        notice.postDelayed(hideNotice, 1_250)
    }

    fun hideFeedback() {
        notice.removeCallbacks(hideNotice)
        notice.visibility = View.GONE
    }

    fun setLoading(loading: Boolean) {
        status.visibility = if (loading) View.VISIBLE else View.GONE
    }

    fun setCaption(value: String) {
        if (caption.text.toString() == value) return
        caption.text = value
        caption.visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
    }

    fun setTransport(ready: Boolean, playing: Boolean, completed: Boolean) {
        toggle.isEnabled = ready
        rewind.isEnabled = ready
        forward.isEnabled = ready
        val action = if (playing) "Pause video" else if (completed) "Replay video" else "Play video"
        if (toggle.contentDescription != action) {
            toggle.contentDescription = action
            toggle.setImageDrawable(PlayerGlyphDrawable(if (playing) PlayerGlyph.PAUSE else PlayerGlyph.PLAY, INK, dp(24)))
        }
    }

    fun setPosition(position: Int, duration: Int, scrubbing: Boolean) {
        seek.isEnabled = duration > 0
        if (!scrubbing) {
            seek.max = duration.coerceAtLeast(1)
            seek.progress = position.coerceIn(0, seek.max)
        }
        val current = if (scrubbing) seek.progress else position
        val played = timeLabel(current)
        val left = "−${timeLabel(duration - current)}"
        if (elapsed.text.toString() != played) elapsed.text = played
        if (remaining.text.toString() != left) remaining.text = left
    }

    private fun positionCaption() {
        val offset = if (footer.visibility == View.VISIBLE) footer.height.coerceAtLeast(bottomInset) else bottomInset
        val margin = offset + dp(12)
        if (captionPosition.bottomMargin == margin) return
        captionPosition.bottomMargin = margin
        caption.layoutParams = captionPosition
    }

    private fun updateVideoScale() {
        val (x, y) = scaling.scale(root.width, root.height, video.width, video.height, sourceWidth, sourceHeight)
        video.scaleX = x
        video.scaleY = y
    }

    private fun row() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }

    private fun label(value: String, size: Int, color: Int = TEXT) = TextView(context).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
    }

    private fun icon(symbol: PlayerGlyph, description: String, fill: Int = Color.TRANSPARENT, tint: Int = TEXT) = ImageButton(context).apply {
        contentDescription = description
        tooltipText = description
        scaleType = ImageView.ScaleType.CENTER
        setImageDrawable(PlayerGlyphDrawable(symbol, tint, dp(24)))
        setPadding(0, 0, 0, 0)
        isFocusable = true
        background = ripple(fill)
    }

    private fun step(value: String, description: String) = label(value, 15).apply {
        contentDescription = description
        tooltipText = description
        gravity = Gravity.CENTER
        typeface = Typeface.DEFAULT_BOLD
        isFocusable = true
        background = ripple(Color.TRANSPARENT)
    }

    private fun gradient(orientation: GradientDrawable.Orientation) =
        GradientDrawable(orientation, intArrayOf(0xFC201C18.toInt(), 0xA0201C18.toInt()))

    private fun ripple(fill: Int) = RippleDrawable(ColorStateList.valueOf(0x30FFF3E9), shape(fill, 12), shape(Color.WHITE, 12))

    private fun shape(fill: Int, radius: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
    }

    private fun dp(value: Int) = (context.resources.displayMetrics.density * value + 0.5f).toInt()

    private fun timeLabel(ms: Int): String {
        val seconds = ms.coerceAtLeast(0) / 1_000
        return if (seconds < 3_600) String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
        else String.format(Locale.US, "%d:%02d:%02d", seconds / 3_600, seconds / 60 % 60, seconds % 60)
    }

    private companion object {
        val TEXT = 0xFFF7F3EB.toInt()
        val MUTED = 0xFFD1BDB0.toInt()
        val ACCENT = 0xFFFF856D.toInt()
        val INK = 0xFF201C18.toInt()
    }
}
