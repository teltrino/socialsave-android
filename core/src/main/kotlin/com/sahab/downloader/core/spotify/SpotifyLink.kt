package com.sahab.downloader.core.spotify

import java.net.URI
import java.util.Locale

enum class SpotifyLinkKind(val path: String) { TRACK("track"), PLAYLIST("playlist") }

@ConsistentCopyVisibility
data class SpotifyLink private constructor(val kind: SpotifyLinkKind, val id: String) {
    val key: String get() = "spotify:${kind.path}:$id"
    val url: String get() = "https://open.spotify.com/${kind.path}/$id"
    val embedUrl: String get() = "https://open.spotify.com/embed/${kind.path}/$id"

    companion object {
        private val links = Regex("""https?://[^\s<>"']+|spotify:(?:track|playlist):[A-Za-z0-9]+""", RegexOption.IGNORE_CASE)
        private val localizedPath = Regex("intl-[a-zA-Z]{2,3}(?:-[a-zA-Z]{2})?")
        private val idPattern = Regex("[A-Za-z0-9]{22}")

        fun fromText(input: String): SpotifyLink? = links.findAll(input).firstNotNullOfOrNull { match ->
            parse(match.value.trimEnd('.', ',', '،', '!', '?', ')', ']', '}'))
        }

        fun parse(input: String): SpotifyLink? {
            val uri = runCatching { URI(input.trim()) }.getOrNull() ?: return null
            val parts = when (uri.scheme?.lowercase(Locale.ROOT)) {
                "spotify" -> uri.rawSchemeSpecificPart.split(':')
                "https", "http" -> {
                    if (!uri.host.equals("open.spotify.com", ignoreCase = true) ||
                        uri.rawUserInfo != null || uri.port != -1) return null
                    uri.rawPath.trim('/').split('/').dropWhile { localizedPath.matches(it) || it == "embed" }
                }
                else -> return null
            }
            if (parts.size != 2 || !idPattern.matches(parts[1])) return null
            val kind = SpotifyLinkKind.entries.firstOrNull { it.path == parts[0] } ?: return null
            return SpotifyLink(kind, parts[1])
        }
    }
}
