package com.sahab.downloader

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

internal enum class PlayerGlyph {
    PLAY, PAUSE, PREVIOUS, NEXT, SHUFFLE, REPEAT, REPEAT_ONE, DISMISS, MORE, QUEUE, CHEVRON, SUBTITLES, ROTATE, UNLOCK,
}

internal class PlayerGlyphDrawable(
    private val symbol: PlayerGlyph,
    color: Int,
    private val size: Int,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.65f
    }
    private val path = Path()

    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val saved = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        paint.style = Paint.Style.STROKE
        when (symbol) {
            PlayerGlyph.PLAY -> fill(canvas, 8f, 4.5f, 20f, 12f, 8f, 19.5f)
            PlayerGlyph.PAUSE -> {
                paint.style = Paint.Style.FILL
                canvas.drawRoundRect(6f, 5f, 10f, 19f, 1f, 1f, paint)
                canvas.drawRoundRect(14f, 5f, 18f, 19f, 1f, 1f, paint)
            }
            PlayerGlyph.PREVIOUS -> {
                fill(canvas, 18.5f, 5.5f, 8.5f, 12f, 18.5f, 18.5f)
                paint.style = Paint.Style.STROKE
                line(canvas, 5.5f, 5.5f, 5.5f, 18.5f)
            }
            PlayerGlyph.NEXT -> {
                fill(canvas, 5.5f, 5.5f, 15.5f, 12f, 5.5f, 18.5f)
                paint.style = Paint.Style.STROKE
                line(canvas, 18.5f, 5.5f, 18.5f, 18.5f)
            }
            PlayerGlyph.SHUFFLE -> {
                line(canvas, 3f, 6f, 7f, 6f, 9.5f, 9.2f)
                line(canvas, 3f, 18f, 7f, 18f, 17f, 6f, 21f, 6f)
                line(canvas, 18f, 3f, 21f, 6f, 18f, 9f)
                line(canvas, 14.5f, 14.8f, 17f, 18f, 21f, 18f)
                line(canvas, 18f, 15f, 21f, 18f, 18f, 21f)
            }
            PlayerGlyph.REPEAT, PlayerGlyph.REPEAT_ONE -> {
                line(canvas, 19f, 8f, 19f, 7f, 6f, 7f, 4f, 9f, 4f, 12f)
                line(canvas, 16f, 4f, 19f, 7f, 16f, 10f)
                line(canvas, 5f, 16f, 5f, 17f, 18f, 17f, 20f, 15f, 20f, 12f)
                line(canvas, 8f, 14f, 5f, 17f, 8f, 20f)
                if (symbol == PlayerGlyph.REPEAT_ONE) line(canvas, 10.5f, 11.5f, 12.5f, 10.5f, 12.5f, 14.5f)
            }
            PlayerGlyph.DISMISS -> line(canvas, 5.5f, 9f, 12f, 15.5f, 18.5f, 9f)
            PlayerGlyph.MORE -> {
                paint.style = Paint.Style.FILL
                canvas.drawCircle(5.6f, 12f, 1.35f, paint)
                canvas.drawCircle(12f, 12f, 1.35f, paint)
                canvas.drawCircle(18.4f, 12f, 1.35f, paint)
            }
            PlayerGlyph.QUEUE -> {
                line(canvas, 4f, 6f, 20f, 6f)
                line(canvas, 4f, 12f, 20f, 12f)
                line(canvas, 4f, 18f, 11f, 18f)
                fill(canvas, 15f, 15.5f, 20f, 18.5f, 15f, 21.5f)
            }
            PlayerGlyph.CHEVRON -> line(canvas, 9f, 5.5f, 15.5f, 12f, 9f, 18.5f)
            PlayerGlyph.SUBTITLES -> {
                canvas.drawRoundRect(3f, 5f, 21f, 19f, 3f, 3f, paint)
                line(canvas, 6.5f, 12.5f, 10f, 12.5f)
                line(canvas, 13f, 12.5f, 17.5f, 12.5f)
                line(canvas, 6.5f, 15.5f, 14.5f, 15.5f)
            }
            PlayerGlyph.ROTATE -> {
                val rotation = canvas.save()
                canvas.rotate(-26f, 12f, 12f)
                canvas.drawRoundRect(8.5f, 5.5f, 15.5f, 18.5f, 1.5f, 1.5f, paint)
                canvas.restoreToCount(rotation)
                line(canvas, 3.5f, 9.5f, 3.5f, 6f, 6.5f, 3.5f)
                line(canvas, 1.5f, 7.5f, 3.5f, 9.5f, 5.5f, 7.5f)
                line(canvas, 20.5f, 14.5f, 20.5f, 18f, 17.5f, 20.5f)
                line(canvas, 18.5f, 16.5f, 20.5f, 14.5f, 22.5f, 16.5f)
            }
            PlayerGlyph.UNLOCK -> {
                canvas.drawRoundRect(5f, 10f, 19f, 21f, 3f, 3f, paint)
                canvas.drawArc(8f, 3f, 16f, 13f, 180f, 180f, false, paint)
                line(canvas, 8f, 8f, 8f, 10f)
                line(canvas, 12f, 14f, 12f, 17f)
            }
        }
        canvas.restoreToCount(saved)
    }

    private fun line(canvas: Canvas, vararg points: Float) {
        path.reset()
        path.moveTo(points[0], points[1])
        for (index in 2 until points.size step 2) path.lineTo(points[index], points[index + 1])
        canvas.drawPath(path, paint)
    }

    private fun fill(canvas: Canvas, vararg points: Float) {
        paint.style = Paint.Style.FILL
        line(canvas, *points)
    }
}
