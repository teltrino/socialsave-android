package com.sahab.downloader.core.playlist

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistOrderTest {
    @Test
    fun customOrderSurvivesRefreshAndAppendsNewItemsInSourceOrder() {
        val previous = listOf("second", "kept-offline", "first", "removed-unavailable")
        val refreshed = linkedMapOf(
            "first" to 1L,
            "new-first" to 4L,
            "second" to 20L, // A replacement download has the same source identity and a new job ID.
            "new-second" to 5L,
            "kept-offline" to 3L,
        )

        assertEquals(listOf(20L, 3L, 1L, 4L, 5L), mergeSyncedPlaylistOrder(previous, refreshed))
        assertEquals(listOf(1L, 4L, 20L, 5L, 3L), refreshed.values.toList())
    }

    @Test
    fun playlistWithoutCustomOrderFollowsRefreshOrder() {
        assertEquals(
            listOf(2L, 1L, 3L),
            mergeSyncedPlaylistOrder(emptyList(), linkedMapOf("second" to 2L, "first" to 1L, "kept" to 3L)),
        )
    }
}
