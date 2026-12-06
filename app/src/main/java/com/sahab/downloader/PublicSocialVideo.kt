package com.sahab.downloader

import com.sahab.downloader.core.media.MediaKind
import com.sahab.downloader.core.media.MediaRequest
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONObject

/** A direct MP4 path for public Facebook Reel pages. The caller keeps yt-dlp as a fallback. */
internal object PublicSocialVideo {
    private const val MAX_PAGE_BYTES = 4 * 1024 * 1024
    private const val MAX_VIDEO_BYTES = 512L * 1024 * 1024
    private const val MAX_REDIRECTS = 3
    private const val USER_AGENT = "TellawyDownloader/1.3"
    private val reel = Regex("/reel/(\\d{5,24})/?")
    private val shortLink = Regex("/[A-Za-z0-9_-]{2,128}/?")
    private val sharedReel = Regex("/share/r/[A-Za-z0-9_-]{2,128}/?")
    private val pageHosts = setOf("facebook.com", "www.facebook.com", "m.facebook.com", "fb.watch")
    private val jsonScripts = Regex("""<script\b[^>]*\btype\s*=\s*(['"])application/json\1[^>]*>(.*?)</script\s*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    fun supports(request: MediaRequest): Boolean = request.kind == MediaKind.VIDEO &&
        request.height == DownloadSettings.BEST_AVAILABLE && startAddress(request.url) != null

    fun download(
        link: String,
        staging: File,
        checkActive: () -> Unit,
        activeConnection: (HttpURLConnection?) -> Unit,
        progress: (Int) -> Unit,
    ): File? {
        val start = startAddress(link) ?: return null
        var partial: File? = null
        try {
            val page = request(start, "text/html", ::isPageAddress, checkActive, activeConnection) { connection ->
                val id = reelId(URI(connection.url.toString())) ?: return@request null
                val requested = reelId(start)
                if (requested != null && id != requested) return@request null
                if (!connection.contentType.orEmpty().startsWith("text/html", ignoreCase = true)) return@request null
                val html = connection.inputStream.use { it.readPage(checkActive) }
                val media = findFacebookMp4(html, id, checkActive) ?: return@request null
                id to media
            } ?: return null

            val target = File(staging, "Facebook Reel ${page.first}.mp4")
            partial = target
            request(page.second, "video/mp4", ::isMediaAddress, checkActive, activeConnection) { connection ->
                if (!connection.contentType.orEmpty().substringBefore(';').equals("video/mp4", ignoreCase = true)) {
                    throw IOException("Unexpected social video response type")
                }
                val length = connection.contentLengthLong
                if (length > MAX_VIDEO_BYTES || (length > 0 && staging.usableSpace < length)) {
                    throw IOException("Not enough space or video exceeds direct download limit")
                }
                connection.inputStream.buffered().use { input ->
                    val header = ByteArray(8)
                    DataInputStream(input).readFully(header)
                    if (!hasMp4Header(header)) throw IOException("The social video response was not an MP4")
                    target.outputStream().buffered().use { output ->
                        output.write(header)
                        val buffer = ByteArray(64 * 1024)
                        var total = header.size.toLong()
                        while (true) {
                            checkActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > MAX_VIDEO_BYTES) throw IOException("Video exceeds direct download limit")
                            output.write(buffer, 0, count)
                            progress(if (length > 0) (total * 100 / length).toInt().coerceIn(0, 100) else -1)
                        }
                        if (total <= header.size || (length >= 0 && total != length)) throw IOException("Incomplete social video")
                    }
                }
            }
            checkActive()
            partial = null
            return target
        } catch (e: IOException) {
            checkActive()
            return null
        } finally {
            partial?.delete()
        }
    }

    internal fun findFacebookMp4(html: String, reelId: String, checkActive: () -> Unit = {}): URI? {
        for (script in jsonScripts.findAll(html)) {
            checkActive()
            val json = script.groupValues[2]
            if ("videoDeliveryLegacyFields" !in json) continue
            val root = runCatching { JSONObject(json) }.getOrNull() ?: continue
            val pending = ArrayDeque<Any>()
            pending.add(root)
            while (pending.isNotEmpty()) {
                checkActive()
                when (val node = pending.removeLast()) {
                    is JSONObject -> {
                        if (node.optString("id") == reelId) {
                            val file = playableReel(node)
                            if (file != null) return file
                        }
                        node.keys().forEach { key ->
                            val value = node.opt(key)
                            if (value is JSONObject || value is JSONArray) pending.add(value)
                        }
                    }
                    is JSONArray -> for (index in 0 until node.length()) {
                        val value = node.opt(index)
                        if (value is JSONObject || value is JSONArray) pending.add(value)
                    }
                }
            }
        }
        return null
    }

    private fun playableReel(node: JSONObject): URI? {
        val delivery = node.optJSONObject("videoDeliveryLegacyFields") ?: return null
        if (node.optString("video_status_type") != "OK" || node.optBoolean("is_live_streaming") ||
            node.optBoolean("is_video_broadcast") || !node.isNull("warning_screen_renderer") || !node.isNull("cix_screen")) return null
        if (!node.isNull("drm_info")) {
            val drm = runCatching { JSONObject(node.getString("drm_info")) }.getOrNull() ?: return null
            if (!drm.isNull("graph_api_video_license_uri") || drm.optJSONObject("video_license_uri_map")?.length() != 0) return null
        }
        return listOf("browser_native_hd_url", "browser_native_sd_url")
            .firstNotNullOfOrNull { mediaAddress(delivery.optString(it)) }
    }

    private fun <T> request(
        start: URI,
        accept: String,
        allowed: (URI) -> Boolean,
        checkActive: () -> Unit,
        activeConnection: (HttpURLConnection?) -> Unit,
        read: (HttpsURLConnection) -> T,
    ): T {
        var address = start
        repeat(MAX_REDIRECTS + 1) {
            checkActive()
            if (!allowed(address)) throw IOException("Unexpected social media address")
            val connection = (address.toURL().openConnection() as HttpsURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 5_000
                readTimeout = 6_000
                useCaches = false
                allowUserInteraction = false
                setRequestProperty("Accept", accept)
                setRequestProperty("Accept-Encoding", "identity")
                setRequestProperty("User-Agent", USER_AGENT)
            }
            activeConnection(connection)
            try {
                checkActive()
                when (connection.responseCode) {
                    HttpURLConnection.HTTP_OK -> return read(connection)
                    301, 302, 303, 307, 308 -> {
                        val location = connection.getHeaderField("Location").orEmpty()
                        address = runCatching { address.resolve(location) }.getOrNull()
                            ?: throw IOException("Invalid social media redirect")
                    }
                    else -> throw IOException("The social media request did not succeed")
                }
            } finally {
                activeConnection(null)
                connection.disconnect()
            }
        }
        throw IOException("Too many social media redirects")
    }

    private fun InputStream.readPage(checkActive: () -> Unit): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            checkActive()
            val count = read(buffer)
            if (count < 0) break
            if (output.size() + count > MAX_PAGE_BYTES) throw IOException("Social metadata exceeds direct download limit")
            output.write(buffer, 0, count)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    internal fun startAddress(link: String): URI? {
        val address = runCatching { URI(link) }.getOrNull() ?: return null
        if (!isPageAddress(address)) return null
        val id = reelId(address)
        if (id != null) return URI("https://www.facebook.com/reel/$id")
        return address
    }

    private fun reelId(address: URI): String? = reel.matchEntire(address.path.orEmpty())?.groupValues?.get(1)

    private fun isPageAddress(address: URI): Boolean {
        if (!trustedHttps(address) || address.host.lowercase() !in pageHosts) return false
        val path = address.path.orEmpty()
        return if (address.host.equals("fb.watch", ignoreCase = true)) shortLink.matches(path)
            else reelId(address) != null || sharedReel.matches(path)
    }

    internal fun mediaAddress(link: String): URI? = runCatching { URI(link) }.getOrNull()?.takeIf(::isMediaAddress)

    private fun isMediaAddress(address: URI): Boolean = trustedHttps(address) && address.host.lowercase().endsWith(".fbcdn.net")

    private fun trustedHttps(address: URI): Boolean = address.scheme.equals("https", ignoreCase = true) &&
        address.host != null && address.rawUserInfo == null && (address.port == -1 || address.port == 443)

    internal fun hasMp4Header(header: ByteArray): Boolean = header.size >= 8 &&
        header.copyOfRange(4, 8).contentEquals(byteArrayOf(0x66, 0x74, 0x79, 0x70))
}
