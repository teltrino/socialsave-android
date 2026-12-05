package com.sahab.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoSizingTest {
    @Test fun fitDoesNotTouchThePlatformLayoutAndCropKeepsTheAspect() {
        assertEquals(1f to 1f, VideoSizing.FIT.scale(400, 800, 400, 225, 160, 90))
        val (x, y) = VideoSizing.CROP.scale(400, 800, 400, 225, 160, 90)
        assertEquals(x, y, 0.001f)
        assertEquals(800f, 225 * y, 0.001f)
    }

    @Test fun stretchAndExplicitAspectsFillTheirTargetBounds() {
        assertEquals(1f to 2f, VideoSizing.STRETCH.scale(400, 800, 400, 400, 160, 160))
        val modes = mapOf(VideoSizing.WIDESCREEN to 16f / 9, VideoSizing.STANDARD to 4f / 3, VideoSizing.ULTRAWIDE to 19f / 6)
        for ((mode, ratio) in modes) {
            val (x, y) = mode.scale(800, 400, 225, 400, 90, 160)
            assertEquals(ratio, 225 * x / (400 * y), 0.001f)
            assertEquals(minOf(800f, 400 * ratio), 225 * x, 0.001f)
        }
    }

    @Test fun originalPixelModeAndUnmeasuredViewsAreSafe() {
        assertEquals(0.5f to 0.5f, VideoSizing.CENTER.scale(400, 800, 320, 180, 160, 90))
        assertEquals(1f to 1f, VideoSizing.CROP.scale(0, 800, 320, 180, 160, 90))
        assertEquals(1f to 1f, VideoSizing.CENTER.scale(400, 800, 320, 180, 0, 0))
    }

    @Test fun jumpTimeSupportsSecondsAndClockFormats() {
        assertEquals(90_000, videoTimeInputMillis("90"))
        assertEquals(90_000, videoTimeInputMillis(" 01:30 "))
        assertEquals(3_723_000, videoTimeInputMillis("1:02:03"))
        listOf("", "1:", "1:60", "1:00:90", "1:2:3:4", "-1", "999999999").forEach {
            assertNull(videoTimeInputMillis(it))
        }
    }
}
