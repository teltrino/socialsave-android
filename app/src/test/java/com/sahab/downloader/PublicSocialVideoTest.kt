package com.sahab.downloader

import com.sahab.downloader.core.media.DownloadLinks
import com.sahab.downloader.core.media.MediaKind
import org.junit.Assert.*
import org.junit.Test

class PublicSocialVideoTest {
    private val reel = "https://www.facebook.com/reel/123456789"

    @Test fun usesDirectSocialExtractionOnlyForBestAvailableFacebookVideo() {
        val request = DownloadLinks.socialVideo(reel)
        assertTrue(PublicSocialVideo.supports(request))
        assertFalse(PublicSocialVideo.supports(request.copy(height = 720)))
        assertFalse(PublicSocialVideo.supports(request.copy(kind = MediaKind.AUDIO)))
        assertFalse(PublicSocialVideo.supports(request.copy(url = "https://youtube.com/shorts/example")))
        assertFalse(PublicSocialVideo.supports(request.copy(url = "https://www.instagram.com/reel/example/")))
    }

    @Test fun canonicalizesAReelAndKeepsOnlyRecognizedShareRoutes() {
        assertEquals(reel, PublicSocialVideo.startAddress("https://m.facebook.com/reel/123456789/?mibextid=abc").toString())
        assertNotNull(PublicSocialVideo.startAddress("https://www.facebook.com/share/r/abcDEF/"))
        assertNotNull(PublicSocialVideo.startAddress("https://fb.watch/abcDEF/"))
        assertNull(PublicSocialVideo.startAddress("http://www.facebook.com/reel/123456789"))
        assertNull(PublicSocialVideo.startAddress("https://fb.watch/"))
        assertNull(PublicSocialVideo.startAddress("https://www.facebook.com/login/"))
        assertNull(PublicSocialVideo.startAddress("https://facebook.com.example.org/reel/123456789"))
    }

    @Test fun rejectsNonFacebookVideoOriginsAndNonMp4Responses() {
        assertNotNull(PublicSocialVideo.mediaAddress("https://video.fna.fbcdn.net/path/video.mp4?token=example"))
        assertNull(PublicSocialVideo.mediaAddress("https://video.fna.fbcdn.net.example.org/video.mp4"))
        assertNull(PublicSocialVideo.mediaAddress("https://user@video.fna.fbcdn.net/video.mp4"))
        assertNull(PublicSocialVideo.mediaAddress("https://video.fna.fbcdn.net:8080/video.mp4"))
        assertNull(PublicSocialVideo.mediaAddress("http://video.fna.fbcdn.net/video.mp4"))
        assertTrue(PublicSocialVideo.hasMp4Header(byteArrayOf(0, 0, 0, 24) + "ftyp".toByteArray()))
        assertFalse(PublicSocialVideo.hasMp4Header("<!doctype html>".toByteArray()))
    }
}
