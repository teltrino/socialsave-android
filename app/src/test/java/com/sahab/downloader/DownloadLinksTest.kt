package com.sahab.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadLinksTest {
    @Test fun recognizesSocialShareLinks() {
        listOf(
            "https://www.facebook.com/reel/1234567890123456",
            "https://m.facebook.com/share/r/demo/",
            "https://fb.watch/demo/",
            "https://www.instagram.com/reel/example/",
            "https://vm.tiktok.com/example/",
            "https://x.com/example/status/1790637656616943991",
            "https://mobile.twitter.com/example/status/1790637656616943991",
        ).forEach { assertTrue(it, DownloadLinks.isSocial(it)) }
    }

    @Test fun normalizesDirectReelsAndKeepsShortLinksAndXMediaIndexes() {
        assertEquals("https://www.instagram.com/reel/example/", DownloadLinks.socialVideo("https://www.instagram.com/person/reel/example/?igsh=sample").url)
        assertEquals("https://www.tiktok.com/@creator/video/123", DownloadLinks.socialVideo("https://www.tiktok.com/@creator/video/123?share_id=sample").url)
        assertEquals("https://vm.tiktok.com/abc/", DownloadLinks.socialVideo("https://vm.tiktok.com/abc/").url)
        assertTrue(DownloadLinks.isTwitterPost("https://x.com/i/web/status/1790637656616943991/video/2"))
        assertFalse(DownloadLinks.isTwitterPost("https://x.com/example"))
    }

    @Test fun keepsYouTubeShortsAndPlaylistsOnYouTube() {
        listOf(
            "https://www.youtube.com/shorts/aqz-KE-bpKQ",
            "https://youtu.be/aqz-KE-bpKQ",
            "https://music.youtube.com/playlist?list=PL-Demo",
        ).forEach {
            assertTrue(it, DownloadLinks.isYouTube(it))
            assertFalse(it, DownloadLinks.isSocial(it))
        }
    }

    @Test fun ignoresDomainNamesInTheWrongPartOfTheUrl() {
        listOf(
            "https://facebook.com.example.org/reel/example",
            "https://notfacebook.com/reel/example",
            "https://example.org/share?url=https://facebook.com/",
            "https://user@facebook.com/reel/example",
            "file://facebook.com/reel/example",
        ).forEach { assertFalse(it, DownloadLinks.isSocial(it)) }
    }

    @Test fun usesTheExistingBestAvailableSelectorForSocialVideoAndOldRetries() {
        val link = "https://www.facebook.com/reel/1234567890123456"
        val download = DownloadLinks.socialVideo(link)
        val best = DownloadSettings.height(DownloadSettings.videoLabels.lastIndex)
        assertEquals(MediaKind.VIDEO, download.kind)
        assertEquals(best, download.height)
        assertEquals(best, DownloadLinks.retryHeight(download.copy(height = 720)))
        assertFalse(DownloadSettings.videoFormat(download.height).contains("height<="))
        assertEquals(720, DownloadLinks.retryHeight(download.copy(url = "https://youtu.be/aqz-KE-bpKQ", height = 720)))
        assertEquals(720, DownloadLinks.retryHeight(download.copy(kind = MediaKind.AUDIO, height = 720)))
    }
}
