package com.sahab.downloader

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView

internal data class PlayerArtwork(val image: Bitmap?, val artist: String?) {
    companion object {
        fun read(context: Context, jobId: Long): PlayerArtwork? = runCatching {
            val source = DownloadStore.get(context).savedAudioUri(jobId)
                ?.let(Uri::parse)?.takeIf { it.scheme == "content" } ?: return null
            MediaMetadataRetriever().use { media ->
                media.setDataSource(context, source)
                val artist = media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    ?.trim()?.takeIf(String::isNotEmpty)
                PlayerArtwork(decodeCover(media.embeddedPicture), artist)
            }
        }.getOrNull()

        private fun decodeCover(bytes: ByteArray?): Bitmap? {
            if (bytes == null || bytes.size > 8 * 1024 * 1024) return null
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            val width = options.outWidth
            val height = options.outHeight
            if (width <= 0 || height <= 0) return null
            options.inJustDecodeBounds = false
            options.inSampleSize = 1
            while (maxOf(width, height) / options.inSampleSize > 768) options.inSampleSize *= 2
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        }
    }
}

internal class PlayerCover(context: Context, radiusDp: Int) : FrameLayout(context) {
    private val record = RecordSleeve(context)
    private val photo = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        visibility = GONE
    }
    private var shown: Bitmap? = null

    init {
        background = GradientDrawable().apply {
            setColor(0xFFA65039.toInt())
            cornerRadius = radiusDp * resources.displayMetrics.density
        }
        clipToOutline = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(record, LayoutParams(-1, -1))
        addView(photo, LayoutParams(-1, -1))
    }

    fun show(jobId: Long, bitmap: Bitmap?) {
        record.selectPalette(jobId)
        if (shown === bitmap) return
        shown = bitmap
        photo.animate().cancel()
        photo.setImageBitmap(bitmap)
        photo.visibility = if (bitmap == null) GONE else VISIBLE
        if (bitmap != null && photo.isLaidOut && ValueAnimator.areAnimatorsEnabled()) {
            photo.alpha = 0f
            photo.animate().alpha(1f).setDuration(160).start()
        } else photo.alpha = 1f
    }
}

private class RecordSleeve(context: Context) : View(context) {
    private data class Palette(val paper: Int, val ink: Int, val groove: Int, val label: Int, val edge: Int)

    private val palettes = listOf(
        Palette(0xFFC67159.toInt(), 0xFF352521.toInt(), 0xFF6F493B.toInt(), 0xFFF8DEC0.toInt(), 0xFF9C4A37.toInt()),
        Palette(0xFFCC9C60.toInt(), 0xFF352B22.toInt(), 0xFF786045.toInt(), 0xFFFCE7C0.toInt(), 0xFF9E713D.toInt()),
        Palette(0xFF9F9C76.toInt(), 0xFF2D2F25.toInt(), 0xFF505241.toInt(), 0xFFF0DBAE.toInt(), 0xFF747655.toInt()),
        Palette(0xFFAE8581.toInt(), 0xFF34262A.toInt(), 0xFF714D57.toInt(), 0xFFF7DCC8.toInt(), 0xFF89645F.toInt()),
    )
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var variant = 0

    fun selectPalette(jobId: Long) {
        val index = Math.floorMod(jobId, palettes.size.toLong()).toInt()
        if (index != variant) {
            variant = index
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val colors = palettes[variant]
        val unit = minOf(width, height).toFloat()
        if (unit <= 0f) return
        val centerX = width * .57f
        val centerY = height * .50f
        canvas.drawColor(colors.paper)
        paint.style = Paint.Style.FILL
        paint.color = colors.edge
        canvas.drawRect(0f, 0f, width * .124f, height.toFloat(), paint)
        paint.color = colors.ink
        canvas.drawCircle(centerX, centerY, unit * .373f, paint)
        paint.style = Paint.Style.STROKE
        paint.color = colors.groove
        paint.strokeWidth = (unit * .004f).coerceAtLeast(.6f)
        for (groove in 0..7) {
            canvas.drawCircle(centerX, centerY, unit * (.169f + groove * .025f), paint)
        }
        paint.style = Paint.Style.FILL
        paint.color = colors.label
        canvas.drawCircle(centerX, centerY, unit * .135f, paint)
        paint.color = colors.edge
        canvas.drawCircle(centerX, centerY, unit * .095f, paint)
        paint.color = colors.label
        canvas.drawCircle(centerX, centerY, unit * .064f, paint)
        paint.color = colors.ink
        canvas.drawCircle(centerX, centerY, unit * .019f, paint)
    }
}
