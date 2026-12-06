package com.sahab.downloader.core.playback

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioPlaybackOrderTest {
    @Test fun startingInMiddleKeepsOrderAndWrapVisitsEachOtherTrackOnce() {
        val order = AudioPlaybackOrder()
        order.start(listOf(11L, 12L, 13L, 14L), 13L, shuffle = false)

        assertEquals(listOf(14L), order.following(1, wrap = false).toList())
        assertEquals(listOf(12L, 11L), order.following(-1, wrap = false).toList())
        assertEquals(listOf(14L, 11L, 12L), order.following(1, wrap = true).toList())
        assertEquals(listOf(12L, 11L, 14L), order.following(-1, wrap = true).toList())
    }

    @Test fun shuffleStartsFromChosenTrackAndRestoresOriginalOrder() {
        val order = AudioPlaybackOrder(Random(7))
        order.start(listOf(1L, 2L, 3L, 4L, 4L, 5L), 3L, shuffle = true)

        val shuffled = order.following(1, wrap = false).toList()
        assertEquals(3L, order.currentId)
        assertEquals(listOf(1L, 2L, 4L, 5L), shuffled.sorted())
        assertFalse(order.following(-1, wrap = false).any())

        order.setShuffle(false)
        assertEquals(3L, order.currentId)
        assertEquals(listOf(4L, 5L), order.following(1, wrap = false).toList())
    }

    @Test fun editingThePlaylistUpdatesWhatPlaysAfterTheCurrentTrack() {
        val order = AudioPlaybackOrder()
        order.start(listOf(1L, 2L, 3L, 4L), 2L, shuffle = false)
        order.replace(listOf(3L, 2L, 4L, 1L, 5L))

        assertEquals(2L, order.currentId)
        assertEquals(listOf(4L, 1L, 5L), order.following(1, wrap = false).toList())
        assertEquals(listOf(3L), order.following(-1, wrap = false).toList())
    }

    @Test fun removingCurrentTrackLetsItFinishButNeverRequeuesIt() {
        val order = AudioPlaybackOrder()
        order.start(listOf(1L, 2L, 3L, 4L), 2L, shuffle = false)
        order.replace(listOf(1L, 3L, 4L))

        assertEquals(2L, order.currentId)
        assertFalse(order.currentIsMember)
        assertEquals(listOf(3L, 4L), order.following(1, wrap = false).toList())

        assertTrue(order.select(3L))
        assertFalse(order.select(2L))
        assertEquals(listOf(4L, 1L), order.following(1, wrap = true).toList())
    }

    @Test fun editingAShuffledPlaylistKeepsItsUpcomingOrderAndAddsNewTracks() {
        val order = AudioPlaybackOrder(Random(11))
        order.start(listOf(1L, 2L, 3L, 4L), 1L, shuffle = true)
        val original = order.following(1, wrap = false).toList()

        order.replace(listOf(5L, 1L, 3L, 4L, 6L))

        val upcoming = order.following(1, wrap = false).toList()
        assertEquals(original.filterNot { it == 2L }, upcoming.take(2))
        assertEquals(listOf(5L, 6L), upcoming.drop(2).sorted())
        order.setShuffle(false)
        assertEquals(listOf(3L, 4L, 6L), order.following(1, wrap = false).toList())
    }

    @Test fun singleTrackHasNoSkipTargetEvenWhenWrapping() {
        val order = AudioPlaybackOrder()
        order.start(listOf(7L), 7L, shuffle = false)

        assertTrue(order.currentIsMember)
        assertFalse(order.following(1, wrap = true).any())
        assertFalse(order.following(-1, wrap = true).any())
    }

    @Test fun completionRepeatsOnlyTracksStillInThePlaylist() {
        val order = AudioPlaybackOrder()
        order.start(listOf(1L), 1L, shuffle = false)

        assertEquals(1L, order.afterCompletion(AudioRepeatMode.ONE))
        assertEquals(1L, order.afterCompletion(AudioRepeatMode.ALL))
        assertEquals(null, order.afterCompletion(AudioRepeatMode.OFF))

        order.replace(listOf(2L))
        assertEquals(2L, order.afterCompletion(AudioRepeatMode.ONE))
        assertEquals(2L, order.afterCompletion(AudioRepeatMode.ALL))
    }
}
