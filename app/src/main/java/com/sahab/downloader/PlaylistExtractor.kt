package com.sahab.downloader

import android.content.Context
import com.sahab.downloader.core.playlist.PlaylistEntry
import com.sahab.downloader.core.playlist.PlaylistSnapshot
import com.yausername.youtubedl_android.YoutubeDL
import org.json.JSONObject

object PlaylistExtractor {
    private val videoIdPattern = Regex("[A-Za-z0-9_-]{11}")

    fun read(context: Context, url: String, processId: String): PlaylistSnapshot {
        val canonical = YouTubePlaylistLink.requirePublicUrl(url)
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
            available.putIfAbsent(id, PlaylistEntry(mediaKey(url), url, title.ifBlank { "YouTube video" }))
        }
        return PlaylistSnapshot(playlist.value("title").ifBlank { "YouTube playlist" }, available.values.toList(), unavailable)
    }

    private fun JSONObject.value(key: String) = if (isNull(key)) "" else optString(key).trim()

    private fun String.isUnavailableTitle(): Boolean =
        trim('[', ']').lowercase() in unavailableTitles

    private val unavailableStatuses = setOf("private", "needs_auth", "subscriber_only", "premium_only")
    private val unavailableTitles = setOf("private video", "deleted video", "unavailable video")
}
