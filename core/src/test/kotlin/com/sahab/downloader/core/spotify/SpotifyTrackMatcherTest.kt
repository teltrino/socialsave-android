package com.sahab.downloader.core.spotify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpotifyTrackMatcherTest {
    private val track = SpotifyTrack("Blinding Lights", listOf("The Weeknd"), 200_040)
    private val original = MusicSearchResult("4NRXx6U8ABQ", "Blinding Lights", listOf("The Weeknd - Topic"), 200.0)

    @Test fun rejectsVersionsWithAnUnexpectedArrangementAndPrefersTheOriginalLength() {
        val matches = listOf(
            original.copy(videoId = "AAAAAAAAAAA", title = "Blinding Lights (Live)"),
            original.copy(videoId = "BBBBBBBBBBB", title = "The Weeknd - Blinding Lights (Official Video)", durationSeconds = 263.0),
            original.copy(videoId = "CCCCCCCCCCC", title = "Blinding Lights - Slowed"),
            original.copy(videoId = "DDDDDDDDDDD", title = "The Weeknd - Blinding Lights - Piano Tutorial"),
            original,
        )
        assertEquals(original, SpotifyTrackMatcher.best(track, matches))
        assertNull(SpotifyTrackMatcher.best(track, matches.dropLast(1)))
    }

    @Test fun requiresAnArtistMatchAndUsableVideoMetadata() {
        val matches = listOf(
            original.copy(artistNames = listOf("Another channel")),
            original.copy(durationSeconds = Double.NaN),
            original.copy(videoId = "https://example.org"),
        )
        assertNull(SpotifyTrackMatcher.best(track, matches))
        val credited = original.copy(title = "The Weeknd - Blinding Lights (Official Audio)", artistNames = emptyList())
        assertEquals(credited, SpotifyTrackMatcher.best(track, listOf(credited)))
    }

    @Test fun preservesRequestedVersionsAndNormalizesArabicDiacritics() {
        val arabic = SpotifyTrack("تَمَلِّي معاك", listOf("عمرو دياب"), 266_000)
        val audio = original.copy(title = "تملي معاك", artistNames = listOf("عمرو دياب"), durationSeconds = 266.0)
        assertEquals(audio, SpotifyTrackMatcher.best(arabic, listOf(audio)))

        val live = track.copy(title = "Blinding Lights (Live)")
        val performance = original.copy(title = "The Weeknd – Blinding Lights (Live)", artistNames = listOf("TheWeekndVEVO"))
        assertEquals(performance, SpotifyTrackMatcher.best(live, listOf(original, performance)))
    }
}
