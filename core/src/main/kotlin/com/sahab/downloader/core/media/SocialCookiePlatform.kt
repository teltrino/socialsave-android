package com.sahab.downloader.core.media

import java.net.URI
import java.util.Locale

enum class SocialCookiePlatform(val label: String, private val cookieDomains: Set<String>, private val aliases: Set<String>) {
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

private val sessionIdPattern = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")

fun isSocialSessionId(value: String): Boolean = sessionIdPattern.matches(value)
