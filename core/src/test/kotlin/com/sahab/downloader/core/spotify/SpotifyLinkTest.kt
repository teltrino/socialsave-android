package com.sahab.downloader.core.spotify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpotifyLinkTest {
    private val track = "0VjIjW4GlUZAMYd2vXMi3b"
    private val playlist = "37i9dQZF1DXcBWIGoYBM5M"

    @Test fun canonicalizesSharedAndLocalizedSpotifyLinks() {
        val link = requireNotNull(SpotifyLink.fromText("Try (https://open.spotify.com/intl-ar/track/$track?si=share)."))
        assertEquals(SpotifyLinkKind.TRACK, link.kind)
        assertEquals("https://open.spotify.com/track/$track", link.url)
        assertEquals("spotify:track:$track", link.key)
        assertEquals(link, SpotifyLink.parse("spotify:track:$track"))
    }

    @Test fun distinguishesPlaylistsFromTracks() {
        val link = requireNotNull(SpotifyLink.parse("https://open.spotify.com/embed/playlist/$playlist"))
        assertEquals(SpotifyLinkKind.PLAYLIST, link.kind)
        assertEquals("https://open.spotify.com/embed/playlist/$playlist", link.embedUrl)
    }

    @Test fun rejectsOtherHostsAndTypes() {
        listOf(
            "https://open.spotify.com.example.org/track/$track",
            "https://example.org@open.spotify.com/playlist/$playlist",
            "https://open.spotify.com/album/$track",
            "https://open.spotify.com/track/$track.extra",
            "https://open.spotify.com:8080/track/$track",
            "https://open.spotify.com/track/$track/additional-path",
        ).forEach { assertNull(it, SpotifyLink.parse(it)) }
    }
}
