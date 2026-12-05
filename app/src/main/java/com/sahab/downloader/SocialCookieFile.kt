package com.sahab.downloader

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.util.Locale

internal enum class SocialCookiePlatform(val label: String, private val cookieDomains: Set<String>, private val aliases: Set<String>) {
    FACEBOOK("Facebook", setOf("facebook.com"), setOf("fb.com", "fb.watch")),
    INSTAGRAM("Instagram", setOf("instagram.com"), setOf("instagr.am")),
    TIKTOK("TikTok", setOf("tiktok.com"), emptySet()),
    X("X", setOf("x.com", "twitter.com"), emptySet());

    fun acceptsCookieDomain(domain: String): Boolean = matches(domain, cookieDomains)

    private fun acceptsUrlHost(host: String): Boolean = acceptsCookieDomain(host) || matches(host, aliases)

    companion object {
        fun forUrl(link: String): SocialCookiePlatform? {
            val uri = runCatching { URI(link) }.getOrNull() ?: return null
            if (!uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null || uri.port !in listOf(-1, 443)) return null
            val host = uri.host?.lowercase(Locale.ROOT) ?: return null
            return entries.firstOrNull { it.acceptsUrlHost(host) }
        }

        private fun matches(host: String, domains: Set<String>) = domains.any { host == it || host.endsWith(".$it") }
    }
}

internal object SocialCookieFile {
    const val MAX_FILE_BYTES = 2 * 1024 * 1024
    private const val MAX_COOKIES = 512
    private const val HEADER = "# Netscape HTTP Cookie File"
    private const val HTTP_ONLY = "#HttpOnly_"
    private val hostname = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+")
    private val cookieName = Regex("[!#$%&'*+.^_`|~a-zA-Z0-9-]{1,256}")
    private val expiry = Regex("[0-9]{1,19}(?:\\.[0-9]{1,16})?")

    class Parsed(val text: String, val count: Int)
    class Invalid(message: String) : IllegalArgumentException(message)

    fun read(input: InputStream, platform: SocialCookiePlatform, nowSeconds: Long = System.currentTimeMillis() / 1000): Parsed {
        // Limit the full document before decoding, including unrelated domains and comments.
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        try {
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (output.size() + read > MAX_FILE_BYTES) throw Invalid("The cookie file is larger than 2 MB.")
                output.write(buffer, 0, read)
            }
        } finally {
            buffer.fill(0)
        }
        val bytes = output.toByteArray()
        return try {
            filter(bytes.toString(Charsets.UTF_8), platform, nowSeconds)
        } finally {
            bytes.fill(0)
        }
    }

    private fun filter(text: String, platform: SocialCookiePlatform, nowSeconds: Long): Parsed {
        val lines = text.removePrefix("\uFEFF").lineSequence().iterator()
        val header = if (lines.hasNext()) lines.next().trim() else ""
        if (header != HEADER && header != "# HTTP Cookie File") throw Invalid("Choose a Netscape-format cookies.txt file.")
        val kept = linkedMapOf<Triple<String, String, String>, String>()
        while (lines.hasNext()) {
            val line = lines.next()
            val httpOnly = line.startsWith(HTTP_ONLY)
            if (line.isBlank() || (!httpOnly && line.startsWith('#'))) continue
            val parts = line.removePrefix(HTTP_ONLY).split('\t')
            if (parts.size != 7) continue
            val domain = parts[0].lowercase(Locale.ROOT)
            val root = domain.removePrefix(".")
            if (root.length > 253 || !hostname.matches(root) || !platform.acceptsCookieDomain(root)) continue
            val includeSubdomains = parts[1].uppercase(Locale.ROOT)
            if (includeSubdomains != (if (domain.startsWith('.')) "TRUE" else "FALSE")) continue
            val path = parts[2]
            if (!path.startsWith('/') || path.length > 2048 || path.any { it.code !in 33..126 || it == ';' }) continue
            if (parts[3].uppercase(Locale.ROOT) !in listOf("TRUE", "FALSE")) continue
            val timestamp = parts[4].ifEmpty { "0" }
            if (!expiry.matches(timestamp)) continue
            val expires = timestamp.substringBefore('.').toLongOrNull() ?: continue
            if (expires <= nowSeconds && !(expires == 0L && '.' !in timestamp)) continue
            val name = parts[5]
            val value = parts[6]
            if (!cookieName.matches(name) || value.length > 8192 || value.any {
                    it.code !in 33..126 || it == '"' || it == ',' || it == ';' || it == '\\'
                }) continue
            val prefix = if (httpOnly) HTTP_ONLY else ""
            // Keep even legacy non-Secure cookies on HTTPS for any redirect made by the downloader.
            kept[Triple(domain, path, name)] = "$prefix$domain\t$includeSubdomains\t$path\tTRUE\t$expires\t$name\t$value"
            if (kept.size > MAX_COOKIES) throw Invalid("The file has too many cookies for ${platform.label}.")
        }
        if (kept.isEmpty()) throw Invalid("The file has no unexpired cookies for ${platform.label}.")
        return Parsed(kept.values.joinToString(separator = "\n", prefix = "$HEADER\n", postfix = "\n"), kept.size)
    }
}
