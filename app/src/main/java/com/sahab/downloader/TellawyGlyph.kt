package com.sahab.downloader

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.min

internal enum class TellawySymbol {
    MORE, INFO, ADD, SEARCH, CLOSE, AUDIO, VIDEO, LINK, CHECK, FOLDER, ORDER,
}

internal class TellawyGlyph(
    context: Context,
    private val symbol: TellawySymbol,
    tint: Int,
    private val size: Int = 22,
) : View(context) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        strokeWidth = 1.7f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        style = Paint.Style.STROKE
    }
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val edge = min(min(width, height).toFloat(), size * resources.displayMetrics.density)
        canvas.save()
        canvas.translate((width - edge) / 2, (height - edge) / 2)
        canvas.scale(edge / 24f, edge / 24f)
        ink.style = Paint.Style.STROKE
        when (symbol) {
            TellawySymbol.MORE -> {
                ink.style = Paint.Style.FILL
                canvas.drawCircle(6f, 12f, 1.35f, ink)
                canvas.drawCircle(12f, 12f, 1.35f, ink)
                canvas.drawCircle(18f, 12f, 1.35f, ink)
            }
            TellawySymbol.INFO -> {
                canvas.drawCircle(12f, 12f, 8.25f, ink)
                canvas.drawLine(12f, 11f, 12f, 16f, ink)
                ink.style = Paint.Style.FILL
                canvas.drawCircle(12f, 8f, 1f, ink)
            }
            TellawySymbol.ADD -> {
                canvas.drawLine(5f, 12f, 19f, 12f, ink)
                canvas.drawLine(12f, 5f, 12f, 19f, ink)
            }
            TellawySymbol.SEARCH -> {
                canvas.drawCircle(10.5f, 10.5f, 5.5f, ink)
                canvas.drawLine(14.7f, 14.7f, 20f, 20f, ink)
            }
            TellawySymbol.CLOSE -> {
                canvas.drawLine(7f, 7f, 17f, 17f, ink)
                canvas.drawLine(17f, 7f, 7f, 17f, ink)
            }
            TellawySymbol.AUDIO -> {
                line(canvas, 10f, 16.5f, 10f, 6.5f, 18f, 4.5f, 18f, 14.5f)
                canvas.drawOval(5f, 15.5f, 10f, 19.5f, ink)
                canvas.drawOval(13f, 13.5f, 18f, 17.5f, ink)
            }
            TellawySymbol.VIDEO -> {
                canvas.drawRoundRect(3.5f, 5.5f, 20.5f, 18.5f, 2.1f, 2.1f, ink)
                line(canvas, 10f, 9f, 15f, 12f, 10f, 15f, 10f, 9f)
            }
            TellawySymbol.LINK -> {
                canvas.save()
                canvas.rotate(-38f, 12f, 12f)
                canvas.drawRoundRect(3f, 8.2f, 13f, 15.8f, 3.8f, 3.8f, ink)
                canvas.drawRoundRect(11f, 8.2f, 21f, 15.8f, 3.8f, 3.8f, ink)
                canvas.restore()
            }
            TellawySymbol.CHECK -> line(canvas, 5f, 12f, 10f, 17f, 19f, 7f)
            TellawySymbol.FOLDER -> line(canvas, 4f, 6f, 10f, 6f, 12f, 8.5f, 20f, 8.5f, 20f, 18f, 4f, 18f, 4f, 6f)
            TellawySymbol.ORDER -> {
                line(canvas, 6f, 8f, 9f, 5f, 12f, 8f)
                canvas.drawLine(9f, 5f, 9f, 17f, ink)
                line(canvas, 12f, 16f, 15f, 19f, 18f, 16f)
                canvas.drawLine(15f, 19f, 15f, 7f, ink)
            }
        }
        canvas.restore()
    }

    private fun line(canvas: Canvas, vararg points: Float) {
        path.rewind()
        path.moveTo(points[0], points[1])
        for (index in 2 until points.size step 2) path.lineTo(points[index], points[index + 1])
        canvas.drawPath(path, ink)
    }
}
