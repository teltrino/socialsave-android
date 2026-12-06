package com.sahab.downloader.core.download

import com.sahab.downloader.core.media.DownloadState
import com.sahab.downloader.core.media.MediaKind
import com.sahab.downloader.core.media.MediaRequest
import com.sahab.downloader.core.media.DownloadLinks
import com.sahab.downloader.core.media.SocialCookiePlatform
import com.sahab.downloader.core.media.isSocialSessionId

data class DownloadCandidate(
    val id: Long,
    val request: MediaRequest,
    val state: DownloadState,
    val fileReference: String?,
)

interface DownloadEntries {
    fun matching(request: MediaRequest): List<DownloadCandidate>
    fun insert(request: MediaRequest): Long
    fun requeue(id: Long, sessionId: String? = null, height: Int? = null): Boolean
}

interface QueueEditor : DownloadEntries {
    fun retryableRequest(id: Long): MediaRequest?
}

interface DownloadQueueStore {
    // The editor is valid only during the transaction. Candidate order is newest first.
    fun <T> editQueue(edit: (QueueEditor) -> T): T
}

class QueueDownloads(private val store: DownloadQueueStore) {
    fun enqueue(request: MediaRequest): Long {
        validateSession(request, request.socialSessionId)
        return store.editQueue { queue ->
            val matches = queue.matching(request).filter { it.request.matchesQuality(request) }
            val pending = matches.firstOrNull {
                it.state.isInFlight && it.request.socialSessionId == request.socialSessionId
            }
            if (pending != null) return@editQueue pending.id

            val placeholder = matches.firstOrNull { it.state == DownloadState.COMPLETE && it.fileReference == null }
            if (placeholder == null) queue.insert(request) else {
                check(queue.requeue(placeholder.id, request.socialSessionId))
                placeholder.id
            }
        }
    }

    fun retry(id: Long, socialSessionId: String? = null): Boolean = store.editQueue { queue ->
        val request = queue.retryableRequest(id) ?: return@editQueue false
        validateSession(request, socialSessionId)
        queue.requeue(id, socialSessionId, DownloadLinks.retryHeight(request))
    }

    private fun validateSession(request: MediaRequest, sessionId: String?) {
        if (sessionId == null) return
        require(request.kind == MediaKind.VIDEO && isSocialSessionId(sessionId) &&
            SocialCookiePlatform.forUrl(request.url) != null) {
            "Choose a supported HTTPS social video link to use a browser session."
        }
    }
}
