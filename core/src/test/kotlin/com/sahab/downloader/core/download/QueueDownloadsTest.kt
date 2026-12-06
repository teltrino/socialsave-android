package com.sahab.downloader.core.download

import com.sahab.downloader.core.media.BEST_AVAILABLE_HEIGHT
import com.sahab.downloader.core.media.DownloadState
import com.sahab.downloader.core.media.MediaKind
import com.sahab.downloader.core.media.MediaRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueDownloadsTest {
    private val request = MediaRequest("https://www.facebook.com/reel/123", "Reel", MediaKind.VIDEO)
    private val session = "11111111-1111-4111-8111-111111111111"

    @Test fun reusesOnlyWaitingJobsWithTheSameQualityAndSession() {
        val entries = TestQueue()
        val queue = QueueDownloads(entries)
        val public = queue.enqueue(request)
        val authenticated = queue.enqueue(request.copy(socialSessionId = session))
        val higherQuality = queue.enqueue(request.copy(height = 1080))

        assertEquals(3, entries.jobs.size)
        assertEquals(public, queue.enqueue(request))
        assertEquals(authenticated, queue.enqueue(request.copy(socialSessionId = session)))
        assertEquals(higherQuality, queue.enqueue(request.copy(height = 1080)))
    }

    @Test fun missingArchiveMediaKeepsItsIdAndSocialRetryUsesBestAvailable() {
        val entries = TestQueue()
        entries.jobs[1] = DownloadCandidate(1, request, DownloadState.COMPLETE, null)
        val queue = QueueDownloads(entries)

        assertEquals(1L, queue.enqueue(request))
        assertEquals(DownloadState.QUEUED, entries.jobs[1]?.state)
        assertFalse(queue.retry(1))
        entries.jobs[1] = entries.jobs.getValue(1).copy(state = DownloadState.FAILED)
        assertTrue(queue.retry(1, session))
        assertEquals(request.copy(height = BEST_AVAILABLE_HEIGHT, socialSessionId = session), entries.jobs[1]?.request)
    }

    @Test fun aSessionCannotBeQueuedForAnUnsupportedLink() {
        val entries = TestQueue()
        val queue = QueueDownloads(entries)
        assertThrows(IllegalArgumentException::class.java) {
            queue.enqueue(request.copy(url = "https://example.com/demo", socialSessionId = session))
        }
        assertTrue(entries.jobs.isEmpty())
    }

    private class TestQueue : DownloadQueueStore, QueueEditor {
        val jobs = linkedMapOf<Long, DownloadCandidate>()

        override fun <T> editQueue(edit: (QueueEditor) -> T): T = edit(this)

        override fun matching(request: MediaRequest): List<DownloadCandidate> = jobs.values.toList().asReversed()
            .filter { it.request.url == request.url && it.request.kind == request.kind }

        override fun retryableRequest(id: Long): MediaRequest? = jobs[id]?.takeIf { it.state.isRetryable }?.request

        override fun insert(request: MediaRequest): Long {
            val id = jobs.size + 1L
            jobs[id] = DownloadCandidate(id, request, DownloadState.QUEUED, null)
            return id
        }

        override fun requeue(id: Long, sessionId: String?, height: Int?): Boolean {
            val job = jobs[id] ?: return false
            val request = job.request.copy(height = height ?: job.request.height, socialSessionId = sessionId)
            jobs[id] = DownloadCandidate(id, request, DownloadState.QUEUED, null)
            return true
        }
    }
}
