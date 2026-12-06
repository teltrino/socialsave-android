package com.sahab.downloader

import com.sahab.downloader.core.media.BEST_AVAILABLE_HEIGHT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DownloadSettingsTest {
    @Test
    fun bestAvailableSelectorDoesNotLimitEngineResolution() {
        val best = DownloadSettings.height(DownloadSettings.videoLabels.lastIndex)
        assertEquals(BEST_AVAILABLE_HEIGHT, best)
        assertFalse(DownloadSettings.videoFormat(best).contains("height<="))
    }
}
