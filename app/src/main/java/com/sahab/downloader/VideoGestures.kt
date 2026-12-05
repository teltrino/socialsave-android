package com.sahab.downloader

import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.Window
import kotlin.math.abs
import kotlin.math.roundToInt

internal class VideoGestures(
    context: Context,
    private val window: Window,
    private val surface: View,
    private val skip: (Int) -> Unit,
    private val feedback: (String, Boolean) -> Unit,
) : GestureDetector.SimpleOnGestureListener() {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val resolver = context.contentResolver
    private val detector = GestureDetector(context, this).apply { setIsLongpressEnabled(false) }
    var doubleTapEnabled = true
    var swipesEnabled = true
    var locked = false
    private var adjustment: Adjustment? = null

    init {
        surface.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            true
        }
    }

    override fun onDown(event: MotionEvent): Boolean {
        adjustment = null
        return true
    }

    override fun onSingleTapConfirmed(event: MotionEvent): Boolean = surface.performClick()

    override fun onDoubleTap(event: MotionEvent): Boolean {
        if (!locked) {
            if (doubleTapEnabled) skip(if (event.x < surface.width / 2f) -10_000 else 10_000)
            else surface.performClick()
        }
        return true
    }

    override fun onScroll(first: MotionEvent?, event: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
        if (first == null || locked || !swipesEnabled || surface.height == 0) return false
        val rise = first.y - event.y
        val started = adjustment ?: begin(first.x < surface.width / 2f, abs(rise) > abs(first.x - event.x))
            .also { adjustment = it }
        val delta = rise / (surface.height * 0.65f)
        when (started) {
            is Adjustment.Brightness -> {
                val value = (started.initial + delta).coerceIn(MIN_BRIGHTNESS, 1f)
                val attributes = window.attributes
                if (attributes.screenBrightness != value) window.attributes = attributes.apply { screenBrightness = value }
                feedback("Brightness ${(value * 100).roundToInt()}%", true)
            }
            is Adjustment.Volume -> {
                val value = (started.initial + delta * (started.maximum - started.minimum)).roundToInt()
                    .coerceIn(started.minimum, started.maximum)
                val actual = runCatching {
                    if (value != started.requested) {
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, value, 0)
                        started.requested = value
                        started.actual = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                    }
                    started.actual
                }.getOrNull()
                if (actual == null) {
                    adjustment = Adjustment.Ignore
                    feedback("Media volume unavailable", false)
                } else {
                    val percent = ((actual - started.minimum) * 100f / (started.maximum - started.minimum)).roundToInt()
                    feedback("Volume ${percent.coerceIn(0, 100)}%", false)
                }
            }
            Adjustment.Ignore -> Unit
        }
        return started != Adjustment.Ignore
    }

    private fun begin(left: Boolean, vertical: Boolean): Adjustment {
        if (!vertical) return Adjustment.Ignore
        if (left) {
            val override = window.attributes.screenBrightness
            val device = if (override >= 0f) override else runCatching {
                Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
            }.getOrDefault(.5f)
            return Adjustment.Brightness(device.coerceIn(MIN_BRIGHTNESS, 1f))
        }
        return runCatching {
            val min = audio.getStreamMinVolume(AudioManager.STREAM_MUSIC)
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (audio.isVolumeFixed || max <= min) {
                feedback("Media volume unavailable", false)
                Adjustment.Ignore
            } else Adjustment.Volume(audio.getStreamVolume(AudioManager.STREAM_MUSIC), min, max)
        }.getOrDefault(Adjustment.Ignore)
    }

    private sealed interface Adjustment {
        data object Ignore : Adjustment
        data class Brightness(val initial: Float) : Adjustment
        data class Volume(val initial: Int, val minimum: Int, val maximum: Int) : Adjustment {
            var requested = initial
            var actual = initial
        }
    }

    private companion object {
        const val MIN_BRIGHTNESS = 0.04f
    }
}
