package com.sahab.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistLinkTest {
    @Test fun differentShareLinksIdentifyTheSamePlaylist() {
        val canonical = "https://www.youtube.com/playlist?list=PL-Test_01"
        listOf(
            canonical,
            "Listen here: https://music.youtube.com/playlist?list=PL-Test_01&si=share",
            "https://m.youtube.com/watch?v=ODDRRXMi22E&list=PL-Test_01&index=2",
            "(https://youtu.be/ODDRRXMi22E?list=PL-Test_01)",
            "Use https://example.org and https://www.youtube.com/playlist?list=PL%2DTest_01."
        ).forEach { assertEquals(canonical, PlaylistExtractor.canonicalUrl(it)) }
    }

    @Test fun aSingleVideoOrAnImpostorHostIsNotAPlaylist() {
        listOf(
            "https://youtu.be/ODDRRXMi22E",
            "https://www.youtube.com.example.org/playlist?list=PL-Test_01",
            "https://user@www.youtube.com/playlist?list=PL-Test_01",
            "https://www.youtube.com/playlist?list=bad%2Fid",
            "https://www.youtube.com/playlist?list="
        ).forEach { assertNull(PlaylistExtractor.canonicalUrl(it)) }
    }

    @Test fun identifiesTheAccountPrivateLikedVideosList() {
        assertTrue(PlaylistExtractor.isLikedVideos("https://youtube.com/playlist?list=LL"))
        assertFalse(PlaylistExtractor.isLikedVideos("https://youtube.com/playlist?list=PL-Liked-Tracks"))
    }
}
