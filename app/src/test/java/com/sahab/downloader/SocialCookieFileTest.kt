package com.sahab.downloader

import com.sahab.downloader.core.media.SocialCookiePlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SocialCookieFileTest {
    @Test fun keepsOnlyPlatformCookiesAndSecuresTheirTransport() {
        val parsed = parse(
            row("#HttpOnly_.Facebook.com", "first", "fake_value", secure = "FALSE"),
            row("www.facebook.com", "second", "other_fake_value", includeSubdomains = "FALSE", expires = ""),
            row(".instagram.com", "third", "FOREIGN"),
            row(".examplefacebook.com", "fourth", "LOOKALIKE"),
            row(".facebook.com.example.net", "fifth", "MISLEADING_SUFFIX"),
            row(".com", "sixth", "PUBLIC_SUFFIX"),
            row(".facebook.com", "seventh", "INCONSISTENT_SCOPE", includeSubdomains = "FALSE"),
            header = "\uFEFF# Netscape HTTP Cookie File\r\n",
        )

        assertEquals(2, parsed.count)
        assertEquals(
            "# Netscape HTTP Cookie File\n" +
                "#HttpOnly_.facebook.com\tTRUE\t/\tTRUE\t2400\tfirst\tfake_value\n" +
                "www.facebook.com\tFALSE\t/\tTRUE\t0\tsecond\tother_fake_value\n",
            parsed.text,
        )
    }

    @Test fun skipsExpiredAndMalformedRowsAndKeepsLatestCopy() {
        val parsed = parse(
            row(".facebook.com", "session", "OLD", expires = "0"),
            row(".facebook.com", "session", "LATEST", expires = "2400.75"),
            row(".facebook.com", "expired", "EXPIRED", expires = "2000"),
            row(".facebook.com", "injection", "BEFORE\tAFTER"),
            row(".facebook.com", "control", "BEFORE\u0000AFTER"),
            row(".facebook.com", "invalid", "SEMICOLON;"),
        )

        assertEquals(1, parsed.count)
        assertTrue("\t2400\tsession\tLATEST\n" in parsed.text)
        assertFalse("OLD" in parsed.text)
    }

    @Test fun rejectsInvalidOrUnrelatedFilesWithoutRepeatingCookieData() {
        assertThrows(SocialCookieFile.Invalid::class.java) { parse(row(".facebook.com", "sample", "NOT_SHOWN"), header = "[]\n") }
        val error = assertThrows(SocialCookieFile.Invalid::class.java) { parse(row(".instagram.com", "sample", "NOT_SHOWN")) }
        assertFalse(error.message.orEmpty().contains("NOT_SHOWN"))
        assertThrows(SocialCookieFile.Invalid::class.java) {
            SocialCookieFile.read(ByteArray(SocialCookieFile.MAX_FILE_BYTES + 1).inputStream(), SocialCookiePlatform.FACEBOOK)
        }
    }

    @Test fun matchesOnlyHttpsLinksFromSupportedPlatforms() {
        assertEquals(SocialCookiePlatform.FACEBOOK, SocialCookiePlatform.forUrl("https://fb.watch/short-id"))
        assertEquals(SocialCookiePlatform.INSTAGRAM, SocialCookiePlatform.forUrl("https://www.instagram.com/reel/123"))
        assertEquals(SocialCookiePlatform.TIKTOK, SocialCookiePlatform.forUrl("https://vm.tiktok.com/short-id"))
        assertEquals(SocialCookiePlatform.X, SocialCookiePlatform.forUrl("https://www.twitter.com/name/status/123"))
        assertEquals(SocialCookiePlatform.X, SocialCookiePlatform.forUrl("https://x.com:443/name/status/123"))
        assertNull(SocialCookiePlatform.forUrl("http://www.facebook.com/reel/123"))
        assertNull(SocialCookiePlatform.forUrl("https://facebook.com@fake.example/reel/123"))
        assertNull(SocialCookiePlatform.forUrl("https://fake.example@facebook.com/reel/123"))
        assertNull(SocialCookiePlatform.forUrl("https://facebook.com.fake.example/reel/123"))
        assertNull(SocialCookiePlatform.forUrl("https://facebook.com:8080/reel/123"))
        assertNull(SocialCookiePlatform.forUrl("https://www.youtube.com/watch?v=abcdefghijk"))
    }

    private fun parse(vararg rows: String, header: String = "# Netscape HTTP Cookie File\n"): SocialCookieFile.Parsed =
        SocialCookieFile.read((header + rows.joinToString("\r\n")).byteInputStream(), SocialCookiePlatform.FACEBOOK, nowSeconds = 2000)

    private fun row(
        domain: String,
        name: String,
        value: String,
        expires: String = "2400",
        secure: String = "TRUE",
        includeSubdomains: String = "TRUE",
    ) = "$domain\t$includeSubdomains\t/\t$secure\t$expires\t$name\t$value"
}
