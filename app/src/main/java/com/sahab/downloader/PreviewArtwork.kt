package com.sahab.downloader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

object PreviewArtwork {
    private const val MAX_BYTES = 384 * 1024
    private val cache = LruCache<String, Bitmap>(8)

    fun load(link: String): Bitmap? {
        val id = YouTubeLink.videoId(link) ?: return null
        cache.get(id)?.let { return it }
        return runCatching { fetch(id) }.getOrNull()?.also { cache.put(id, it) }
    }

    private fun fetch(id: String): Bitmap? {
        val connection = URL("https://i.ytimg.com/vi/$id/mqdefault.jpg").openConnection() as HttpURLConnection
        connection.connectTimeout = 2500
        connection.readTimeout = 2500
        connection.instanceFollowRedirects = false
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK || connection.contentLengthLong > MAX_BYTES) return null
            val bytes = connection.inputStream.use { source ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (!Thread.currentThread().isInterrupted) {
                    val count = source.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_BYTES) return null
                    output.write(buffer, 0, count)
                }
                if (Thread.currentThread().isInterrupted) return null
                output.toByteArray()
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth !in 1..640 || bounds.outHeight !in 1..360) return null
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } finally {
            connection.disconnect()
        }
    }
}
