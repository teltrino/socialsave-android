package com.sahab.downloader

import java.net.URI
import java.util.Locale

internal object DownloadLinks {
    private val facebook = setOf("facebook.com", "fb.com", "fb.watch")
    private val instagram = setOf("instagram.com", "instagr.am")
    private val tiktok = setOf("tiktok.com")
    private val twitter = setOf("x.com", "twitter.com")
    private val socialDomains = facebook + instagram + tiktok + twitter
    private val youtubeDomains = setOf("youtube.com", "youtu.be", "youtube-nocookie.com")
    private val twitterPost = Regex("/(?:[A-Za-z0-9_]+|i/web)/status/[0-9]+(?:/(?:video|photo)/[0-9]+)?/?")
    private val instagramPost = Regex("/(?:[A-Za-z0-9_.]+/)?(p|reel|reels|tv)/([A-Za-z0-9_-]+)/?")
    private val tiktokVideo = Regex("/@[A-Za-z0-9_.]+/video/[0-9]+/?")

    fun isSocial(link: String) = matches(link, socialDomains)
    fun isYouTube(link: String) = matches(link, youtubeDomains)

    fun socialVideo(link: String): MediaRequest = MediaRequest(publicPostLink(link), "", MediaKind.VIDEO, DownloadSettings.BEST_AVAILABLE)

    fun isTwitterPost(link: String): Boolean = matches(link, twitter) &&
        parse(link)?.rawPath?.let(twitterPost::matches) == true

    private fun publicPostLink(link: String): String {
        val path = parse(link)?.rawPath ?: return link
        if (matches(link, instagram)) {
            val post = instagramPost.matchEntire(path) ?: return link
            val kind = if (post.groupValues[1] == "reels") "reel" else post.groupValues[1]
            return "https://www.instagram.com/$kind/${post.groupValues[2]}/"
        }
        if (matches(link, tiktok) && tiktokVideo.matches(path)) return "https://www.tiktok.com${path.trimEnd('/')}"
        return link
    }

    fun retryHeight(request: MediaRequest): Int =
        if (request.kind == MediaKind.VIDEO && isSocial(request.url)) DownloadSettings.BEST_AVAILABLE else request.height

    private fun matches(link: String, domains: Set<String>): Boolean {
        val uri = parse(link) ?: return false
        if (uri.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https") || uri.rawUserInfo != null) return false
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        return domains.any { host == it || host.endsWith(".$it") }
    }

    private fun parse(link: String) = runCatching { URI(link) }.getOrNull()
}
