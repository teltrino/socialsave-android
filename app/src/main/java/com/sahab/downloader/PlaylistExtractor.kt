package com.sahab.downloader

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder

data class PlaylistEntry(val url: String, val title: String)

data class PlaylistSnapshot(val title: String, val entries: List<PlaylistEntry>, val unavailable: Int)

object PlaylistExtractor {
    private val linkPattern = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val playlistIdPattern = Regex("[A-Za-z0-9_-]{2,128}")
    private val videoIdPattern = Regex("[A-Za-z0-9_-]{11}")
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

    fun read(context: Context, url: String, processId: String): PlaylistSnapshot {
        val canonical = requireNotNull(canonicalUrl(url)) { "Enter a valid YouTube playlist link." }
        require(!isLikedVideos(canonical)) {
            "YouTube keeps Liked videos private. Add those tracks to a public or unlisted playlist and use its link."
        }
        require(!canonical.endsWith("?list=WL")) {
            "Watch Later is private. Use a public or unlisted YouTube playlist."
        }

        val result = Engine.run(context) {
            val request = Engine.request(context, canonical, playlist = true).apply {
                addOption("--flat-playlist")
                addOption("--skip-download")
                addOption("--dump-single-json")
            }
            YoutubeDL.getInstance().execute(request, processId, null).out
        }
        return parse(result)
    }

    internal fun parse(result: String): PlaylistSnapshot {
        val playlist = JSONObject(result)
        val entries = requireNotNull(playlist.optJSONArray("entries")) {
            "YouTube did not return a playlist. Check that it is public or unlisted."
        }
        val available = LinkedHashMap<String, PlaylistEntry>()
        var unavailable = 0
        for (index in 0 until entries.length()) {
            val entry = entries.optJSONObject(index)
            val id = entry?.value("id").orEmpty()
            val title = entry?.value("title").orEmpty()
            if (!videoIdPattern.matches(id) ||
                entry?.value("availability") in unavailableStatuses ||
                title.isUnavailableTitle()
            ) {
                unavailable++
                continue
            }
            val url = "https://www.youtube.com/watch?v=$id"
            available.putIfAbsent(id, PlaylistEntry(url, title.ifBlank { "YouTube video" }))
        }
        return PlaylistSnapshot(playlist.value("title").ifBlank { "YouTube playlist" }, available.values.toList(), unavailable)
    }

    private fun JSONObject.value(key: String) = if (isNull(key)) "" else optString(key).trim()

    private fun String.isUnavailableTitle(): Boolean =
        trim('[', ']').lowercase() in unavailableTitles

    private val unavailableStatuses = setOf("private", "needs_auth", "subscriber_only", "premium_only")
    private val unavailableTitles = setOf("private video", "deleted video", "unavailable video")
}
