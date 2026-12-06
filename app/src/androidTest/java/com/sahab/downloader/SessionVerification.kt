package com.sahab.downloader

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import com.sahab.downloader.core.download.QueueDownloads
import com.sahab.downloader.core.media.DownloadLinks
import com.sahab.downloader.core.media.SocialCookiePlatform
import java.io.File

/** Uses test data in a fresh Android emulator. No requests to a website are made. */
internal class SessionVerification(private val target: Context) {
    fun run() {
        val platform = SocialCookiePlatform.FACEBOOK
        val sessions = SocialCookies(target)
        val resolver = target.contentResolver
        val document = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "Tellawy synthetic cookies.txt")
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/Tellawy verification")
        }))
        try {
            resolver.openOutputStream(document)!!.bufferedWriter().use { output ->
                output.appendLine("# Netscape HTTP Cookie File")
                output.appendLine("#HttpOnly_.facebook.com\tTRUE\t/\tTRUE\t2147483647\ttest_session\tFAKE_FACEBOOK_VALUE")
                output.appendLine(".instagram.com\tTRUE\t/\tTRUE\t2147483647\ttest_session\tFAKE_OTHER_VALUE")
            }
            check(sessions.importSession(platform, document) == 1)
            val first = checkNotNull(sessions.sessionId(platform))
            check(sessions.sessionId(SocialCookiePlatform.INSTAGRAM) == null)
            val publicRequest = DownloadLinks.socialVideo("https://www.facebook.com/reel/1234567890")
            check(!Engine.request(target, publicRequest.url).hasOption("--cookies"))
            var temporary: File? = null
            sessions.withSessionFile(platform, first) { file ->
                temporary = file
                val contents = file.readText()
                check("FAKE_FACEBOOK_VALUE" in contents)
                check("FAKE_OTHER_VALUE" !in contents)
                val engineRequest = Engine.request(target, publicRequest.url, cookieFile = file)
                check(engineRequest.getOption("--cookies") == file.absolutePath)
                check(!engineRequest.hasOption("--remote-components"))
            }
            check(temporary?.exists() == false)
            val jobs = DownloadStore.get(target)
            val guest = QueueDownloads(jobs).enqueue(publicRequest)
            val authenticated = QueueDownloads(jobs).enqueue(publicRequest.copy(socialSessionId = first))
            check(guest != authenticated)
            check(jobs.queueJobs().first { it.id == guest }.request.socialSessionId == null)
            check(jobs.queueJobs().first { it.id == authenticated }.request.socialSessionId == first)
            check(jobs.cancelQueued(guest) && jobs.cancelQueued(authenticated))
            check(QueueDownloads(jobs).retry(authenticated))
            check(jobs.queueJobs().first { it.id == authenticated }.request.socialSessionId == null)
            check(jobs.cancelQueued(authenticated))

            check(sessions.importSession(platform, document) == 1)
            check(sessions.sessionId(platform) != first)
            var openedOldSession = false
            runCatching { sessions.withSessionFile(platform, first) { openedOldSession = true } }
            check(!openedOldSession)
        } finally {
            sessions.removeSession(platform)
            resolver.delete(document, null, null)
        }
        check(sessions.sessionId(platform) == null)
    }
}
