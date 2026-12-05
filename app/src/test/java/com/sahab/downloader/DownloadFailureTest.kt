package com.sahab.downloader

import org.junit.Assert.*
import org.junit.Test

class DownloadFailureTest {
    @Test fun finalErrorSurvivesLongWarningPreamble() {
        val warnings = "WARNING: old engine and skipped formats\n".repeat(1200)
        val error = "ERROR: [youtube] test-id: Requested format is not available"
        val details = DownloadFailure.details(IllegalStateException(warnings + error))
        assertTrue(details.endsWith(error))
        assertEquals("[youtube] test-id: Requested format is not available", DownloadFailure.summary(details))
        assertTrue(details.length <= 24000)
    }

    @Test fun readableErrorsDoNotContainTerminalColorCodes() {
        val details = DownloadFailure.details(Exception("\u001B[31mERROR: HTTP Error 403: Forbidden\u001B[0m"))
        assertFalse(details.contains('\u001B'))
        assertEquals("HTTP Error 403: Forbidden", DownloadFailure.summary(details))
    }

    @Test fun nonExtractorFailuresStillHaveAUsefulMessage() {
        val details = DownloadFailure.details(java.io.IOException("No space left on device"))
        assertEquals("No space left on device", DownloadFailure.summary(details))
    }

    @Test fun distinguishesTheReportedSocialDownloadFailures() {
        assertEquals(SocialDownloadIssue.AGE_RESTRICTED, DownloadFailure.socialIssue(
            "ERROR: [facebook] 2049050132450787: This video is age-restricted and requires authentication. Use --cookies-from-browser or --cookies"
        ))
        assertEquals(SocialDownloadIssue.SIGN_IN, DownloadFailure.socialIssue("ERROR: [facebook] Login required. Use --cookies for authentication"))
        assertEquals(SocialDownloadIssue.UNAVAILABLE, DownloadFailure.socialIssue("ERROR: [facebook] Video #1 is unavailable"))
        assertEquals(SocialDownloadIssue.LIMITED_AUDIENCE, DownloadFailure.socialIssue(
            "ERROR: [facebook] This content isn’t available to everyone:\nIt can’t be seen by certain audiences. Use --cookies for authentication."
        ))
    }

    @Test fun keepsCookieWarningsAndNetworkFailuresSeparate() {
        assertNull(DownloadFailure.socialIssue("WARNING: Try --cookies for authentication\nERROR: HTTP Error 403: Forbidden"))
        assertNull(DownloadFailure.socialIssue("ERROR: [facebook] Requested format is not available."))
        assertTrue(NetworkFailure.canRetry("HTTP Error 403: Forbidden"))
    }

    @Test fun publicTwitterFallbackDoesNotRetryExplicitAccessErrors() {
        assertTrue(DownloadFailure.canTryPublicTwitter("ERROR: [twitter] 123: No video could be found in this tweet"))
        assertTrue(DownloadFailure.canTryPublicTwitter("ERROR: HTTP Error 429: Too Many Requests [twitter]"))
        assertFalse(DownloadFailure.canTryPublicTwitter("ERROR: [twitter] This tweet is protected"))
        assertFalse(DownloadFailure.canTryPublicTwitter("ERROR: [twitter] Login required; use --cookies"))
    }
}
