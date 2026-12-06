package com.sahab.downloader

import java.net.URI
import java.net.URLDecoder

object YouTubePlaylistLink {
    private val linkPattern = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val playlistIdPattern = Regex("[A-Za-z0-9_-]{2,128}")
    private val youtubeHosts = setOf(
        "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be", "www.youtu.be"
    )

    fun canonicalUrl(input: String): String? =
        linkPattern.findAll(input).firstNotNullOfOrNull candidate@ { match ->
            val candidate = match.value.trimEnd('.', ',', '،', '!', '?', ')', ']', '}')
            val uri = runCatching { URI(candidate) }.getOrNull() ?: return@candidate null
            if (uri.host?.lowercase() !in youtubeHosts || uri.rawUserInfo != null) return@candidate null
            val id = uri.rawQuery.orEmpty().split('&').firstNotNullOfOrNull query@ { parameter ->
                if (parameter.substringBefore('=') != "list") return@query null
                runCatching { URLDecoder.decode(parameter.substringAfter('=', ""), "UTF-8") }
                    .getOrNull()?.takeIf(playlistIdPattern::matches)
            }
            id?.let { "https://www.youtube.com/playlist?list=$it" }
        }

    fun isLikedVideos(input: String): Boolean =
        canonicalUrl(input)?.substringAfter("list=")?.startsWith("LL") == true

    fun requirePublicUrl(url: String): String {
        val canonical = requireNotNull(canonicalUrl(url)) { "Enter a valid YouTube playlist link." }
        require(!isLikedVideos(canonical)) {
            "YouTube keeps Liked videos private. Add those tracks to a public or unlisted playlist and use its link."
        }
        require(!canonical.endsWith("?list=WL")) {
            "Watch Later is private. Use a public or unlisted YouTube playlist."
        }

        return canonical
    }
}
