package com.sahab.downloader

import android.content.Context
import com.sahab.downloader.core.spotify.MusicSearchResult
import com.sahab.downloader.core.spotify.SpotifyTrack
import com.sahab.downloader.core.spotify.SpotifyTrackMatcher
import com.yausername.youtubedl_android.YoutubeDL
import org.json.JSONObject

internal object SpotifyAudioSource {
    fun resolve(context: Context, track: SpotifyTrack, processId: String, checkActive: () -> Unit): String {
        val query = "${track.title.take(180)} ${track.artists.first().take(120)}"
            .replace(Regex("\\s+"), " ").trim()
        val result = Engine.run(context) {
            checkActive()
            val request = Engine.request(context, "ytsearch10:$query", playlist = true).apply {
                addOption("--flat-playlist")
                addOption("--skip-download")
                addOption("--dump-single-json")
            }
            YoutubeDL.getInstance().execute(request, processId, null).out
        }
        checkActive()
        val match = SpotifyTrackMatcher.best(track, candidates(result))
            ?: error("No confident YouTube match was found for ${track.displayTitle}. Try the official YouTube link in the YouTube tab.")
        return "https://www.youtube.com/watch?v=${match.videoId}"
    }

    internal fun candidates(result: String): List<MusicSearchResult> {
        val entries = JSONObject(result).optJSONArray("entries") ?: return emptyList()
        return buildList {
            for (index in 0 until entries.length()) {
                val entry = entries.optJSONObject(index) ?: continue
                val availability = entry.opt("availability") as? String
                if (availability != null && availability !in setOf("public", "unlisted")) continue
                val credits = listOf("artist", "channel", "uploader").mapNotNull { entry.opt(it) as? String }
                add(MusicSearchResult(entry.optString("id"), entry.optString("title"), credits, entry.optDouble("duration")))
            }
        }
    }
}
