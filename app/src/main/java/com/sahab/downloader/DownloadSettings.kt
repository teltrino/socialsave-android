package com.sahab.downloader

import com.sahab.downloader.core.media.BEST_AVAILABLE_HEIGHT

object DownloadSettings {
    const val BEST_AVAILABLE = BEST_AVAILABLE_HEIGHT
    val videoLabels = listOf("720p", "1080p", "480p", "Best available")
    val audioLabels = listOf("Best available (VBR)", "320 kbps", "256 kbps", "192 kbps", "128 kbps")
    fun height(index: Int) = intArrayOf(720, 1080, 480, BEST_AVAILABLE).getOrElse(index) { 720 }
    fun audioQuality(index: Int) = listOf("0", "320K", "256K", "192K", "128K").getOrElse(index) { "0" }
    fun videoFormat(height: Int): String {
        val limit = if (height > 0) "[height<=$height]" else ""
        return "bv*${limit}[ext=mp4][vcodec^=avc1][protocol=https]+ba[ext=m4a][protocol=https]/" +
            "b${limit}[ext=mp4][protocol=https]/" +
            "bv*${limit}[ext=mp4]+ba[ext=m4a]/b${limit}[ext=mp4]/bv*$limit+ba/b$limit"
    }
}

object DownloadFailure {
    fun details(error: Throwable): String = (error.message ?: error.javaClass.simpleName)
        .replace(Regex("\u001B\\[[;\\d]*m"), "").takeLast(24000)

    fun summary(details: String): String {
        if (NetworkFailure.isDns(details)) return "Cannot reach the media server (DNS lookup failed). Check your connection or Private DNS settings and retry."
        val lines = details.lines().map { it.trim() }.filter { it.isNotBlank() }
        val error = lines.lastOrNull { it.startsWith("ERROR:") }?.removePrefix("ERROR:")?.trim()
        return (error?.takeIf { it.isNotEmpty() }
            ?: lines.lastOrNull { !it.startsWith("WARNING:") && !it.startsWith("https://") }
            ?: "Unknown error. Open error details for more information.").take(280)
    }

    internal fun socialIssue(details: String): SocialDownloadIssue? {
        val lines = details.lines()
        val lastError = lines.indexOfLast { it.trimStart().startsWith("ERROR:", ignoreCase = true) }
        val message = (if (lastError >= 0) lines.drop(lastError) else lines)
            .filterNot { it.trimStart().startsWith("WARNING:", ignoreCase = true) }
            .joinToString(" ").lowercase().replace('’', '\'')
        return when {
            "age-restricted" in message || "age restricted" in message -> SocialDownloadIssue.AGE_RESTRICTED
            "certain audiences" in message || "isn't available to everyone" in message ||
                "not available to everyone" in message || "this video is private" in message -> SocialDownloadIssue.LIMITED_AUDIENCE
            "--cookies" in message || "login required" in message || "log in to" in message ||
                "sign in to" in message || "login is required" in message -> SocialDownloadIssue.SIGN_IN
            unavailableVideo.containsMatchIn(message) || "content isn't available" in message ||
                "content is unavailable" in message || "content is unreachable" in message -> SocialDownloadIssue.UNAVAILABLE
            else -> null
        }
    }

    private val unavailableVideo = Regex("\\bvideo(?:\\s*#\\d+)?\\s+is\\s+(?:currently\\s+)?(?:unavailable|not available)\\b")

    internal fun canTryPublicTwitter(details: String): Boolean {
        val text = details.lowercase()
        if (socialIssue(details) in setOf(SocialDownloadIssue.AGE_RESTRICTED, SocialDownloadIssue.LIMITED_AUDIENCE, SocialDownloadIssue.SIGN_IN) ||
            "protected" in text || "private" in text || "age-restricted" in text || "not authorized" in text) return false
        return NetworkFailure.canRetry(text) || listOf("[twitter]", "[twitter:").any(text::contains)
    }
}

internal enum class SocialDownloadIssue(val title: String, val guidance: String) {
    AGE_RESTRICTED("Age-restricted video", "Open the original and check that your signed-in account can play it. If you can access it, import your own cookie file in Social → Browser cookies and choose the session download."),
    LIMITED_AUDIENCE("Limited audience", "The source restricts who can view this video. Open the original to check access, or ask its owner for a public link or a copy they can share."),
    SIGN_IN("The source asks for sign-in", "If your signed-in account can play the original, import your own cookie file in Social → Browser cookies and choose the session download. For public posts, you can also try a fresh link from the source."),
    UNAVAILABLE("Video unavailable", "Open the original to see whether the video still plays. If it does, copy the link from the original post and try it in Social. The post may have been removed, restricted, or shared with a link the downloader cannot read."),
}

object NetworkFailure {
    fun isDns(details: String): Boolean {
        val text = details.lowercase()
        return listOf("no address associated with hostname", "name or service not known", "temporary failure in name resolution", "unable to resolve host", "unknownhostexception").any { it in text }
    }

    fun canRetry(details: String): Boolean {
        val text = details.lowercase()
        return isDns(text) || listOf("timed out", "connection reset", "network is unreachable", "connection aborted", "http error 403", "http error 502", "http error 503", "http error 504").any { it in text }
    }
}
