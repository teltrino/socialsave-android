package com.sahab.downloader

import com.sahab.downloader.core.playlist.PlaylistEntry
import com.sahab.downloader.core.playlist.PlaylistSnapshot
import com.sahab.downloader.core.spotify.SpotifyLink
import com.sahab.downloader.core.spotify.SpotifyLinkKind
import com.sahab.downloader.core.spotify.SpotifyTrack
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal object SpotifyCatalog {
    private const val MAX_EMBED_BYTES = 2 * 1024 * 1024
    private val embedState = Regex(
        """<script\b[^>]*\bid=["']__NEXT_DATA__["'][^>]*>(.*?)</script>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    fun fetch(link: SpotifyLink, checkActive: () -> Unit, onConnection: (HttpURLConnection?) -> Unit): JSONObject {
        val connection = URL(link.embedUrl).openConnection() as HttpURLConnection
        connection.apply {
            connectTimeout = 12_000
            readTimeout = 12_000
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", "Mozilla/5.0")
            setRequestProperty("Accept", "text/html")
        }
        onConnection(connection)
        try {
            checkActive()
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) {
                throw IOException(when (status) {
                    401, 403, 404 -> "Spotify did not expose this link in its public preview. Check that it is public and available."
                    429 -> "Spotify is limiting requests. Wait a moment and retry."
                    else -> "Spotify's public preview is unavailable (HTTP $status)."
                })
            }
            val body = connection.inputStream.use { input ->
                val result = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    checkActive()
                    val count = input.read(buffer)
                    if (count == -1) break
                    check(result.size() + count <= MAX_EMBED_BYTES) { "Spotify returned a preview that is too large." }
                    result.write(buffer, 0, count)
                }
                result.toString("UTF-8")
            }
            return readEntity(body, link)
        } finally {
            onConnection(null)
            connection.disconnect()
        }
    }

    internal fun readEntity(html: String, link: SpotifyLink): JSONObject {
        val data = embedState.find(html)?.groupValues?.get(1)?.let { state ->
            runCatching { JSONObject(state) }.getOrNull()
        }
        val entity = data?.optJSONObject("props")?.optJSONObject("pageProps")?.optJSONObject("state")
            ?.optJSONObject("data")?.optJSONObject("entity")
        require(entity?.text("uri") == link.key) {
            "Spotify did not expose this link's metadata in its public preview."
        }
        return checkNotNull(entity)
    }

    fun track(entity: JSONObject): SpotifyTrack {
        val artists = entity.optJSONArray("artists")
        val names = buildList {
            if (artists != null) for (index in 0 until artists.length()) {
                artists.optJSONObject(index)?.text("name")?.takeIf(String::isNotBlank)?.let(::add)
            }
        }
        val title = entity.text("title").ifBlank { entity.text("name") }
        val duration = entity.optLong("duration")
        require(title.isNotBlank() && names.isNotEmpty() && duration > 0) {
            "Spotify did not provide enough information to match this track."
        }
        return SpotifyTrack(title, names, duration)
    }

    fun playlist(entity: JSONObject): PlaylistSnapshot {
        val tracks = requireNotNull(entity.optJSONArray("trackList")) {
            "Spotify did not expose tracks for this playlist. Check that it is public."
        }
        var unavailable = 0
        val entries = buildList {
            for (index in 0 until tracks.length()) {
                val row = tracks.optJSONObject(index)
                val link = row?.text("uri")?.let(SpotifyLink::parse)
                val title = row?.text("title").orEmpty()
                if (link?.kind != SpotifyLinkKind.TRACK || title.isBlank()) {
                    unavailable++
                    continue
                }
                val artist = row?.text("subtitle").orEmpty()
                val label = if (artist.isEmpty()) title else "$title – $artist"
                add(PlaylistEntry(link.key, link.url, label))
            }
        }
        require(entries.isNotEmpty()) { "This Spotify playlist has no songs visible in its public preview." }
        return PlaylistSnapshot(entity.text("title").ifBlank { "Spotify playlist" }, entries, unavailable)
    }

    private fun JSONObject.text(key: String): String = (opt(key) as? String).orEmpty().trim()
}
