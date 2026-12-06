package com.sahab.downloader.core.spotify

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

data class SpotifyTrack(val title: String, val artists: List<String>, val durationMs: Long) {
    val displayTitle: String get() = listOf(title, artists.joinToString(", ")).filter(String::isNotBlank).joinToString(" – ")
}

data class MusicSearchResult(
    val videoId: String,
    val title: String,
    val artistNames: List<String>,
    val durationSeconds: Double,
)

object SpotifyTrackMatcher {
    private val videoId = Regex("[A-Za-z0-9_-]{11}")
    private val marks = Regex("\\p{M}+")
    private val punctuation = Regex("[^\\p{L}\\p{N}]+")
    private val alternateVersions = listOf(
        "live", "remix", "cover", "karaoke", "instrumental", "tribute", "tutorial", "reaction", "mashup",
        "nightcore", "sped up", "slowed", "acoustic", "8d", "remaster", "remastered",
        "ريمكس", "كاريوكي", "حفلة", "لايف", "بدون موسيقى",
    )

    fun best(track: SpotifyTrack, results: List<MusicSearchResult>): MusicSearchResult? {
        val title = normalize(track.title)
        val artists = track.artists.map(::normalize).filter(String::isNotBlank)
        if (title.isBlank() || artists.isEmpty() || track.durationMs <= 0) return null
        val trackSeconds = track.durationMs / 1_000.0
        val tolerance = (trackSeconds * 0.07).coerceIn(6.0, 16.0)
        val versions = alternateVersions.filter { hasPhrase(title, it) }
        return results.mapNotNull { result ->
            if (!videoId.matches(result.videoId) || !result.durationSeconds.isFinite() || result.durationSeconds <= 0) {
                return@mapNotNull null
            }
            val resultTitle = normalize(result.title)
            val difference = abs(result.durationSeconds - trackSeconds)
            if (difference > tolerance || !hasPhrase(resultTitle, title)) return@mapNotNull null
            val credits = result.artistNames.map(::normalize)
            val primary = artists.first()
            val artistInCredits = credits.any {
                hasPhrase(it, primary) || it.replace(" ", "") == primary.replace(" ", "") + "vevo"
            }
            // Require a separate artist match if the words also occur in the track title.
            val outsideTitle = " $resultTitle ".replace(" $title ", " ")
            val artistInTitle = hasPhrase(outsideTitle, primary)
            if (!artistInCredits && !artistInTitle) return@mapNotNull null
            if (alternateVersions.any { it !in versions && hasPhrase(outsideTitle, it) }) return@mapNotNull null
            val score = 100 - difference + (if (artistInCredits) 12 else 0) + (if (resultTitle == title) 4 else 0)
            result to score
        }.maxByOrNull { it.second }?.first
    }

    private fun hasPhrase(text: String, phrase: String): Boolean = " $phrase " in " $text "

    private fun normalize(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKD)
        .replace(marks, "")
        .replace("ـ", "")
        .lowercase(Locale.ROOT)
        .replace(punctuation, " ")
        .trim()
}
