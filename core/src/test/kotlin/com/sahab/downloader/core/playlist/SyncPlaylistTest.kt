package com.sahab.downloader.core.playlist

import com.sahab.downloader.core.download.DownloadCandidate
import com.sahab.downloader.core.media.DownloadState
import com.sahab.downloader.core.media.MediaKind
import com.sahab.downloader.core.media.MediaRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncPlaylistTest {
    private val playlist = LinkedPlaylist(1, "https://www.youtube.com/playlist?list=PL-Example", MediaKind.AUDIO, 0, "320K")
    private val first = "https://youtu.be/aqz-KE-bpKQ"
    private val second = "https://youtu.be/ODDRRXMi22E"
    private val failed = "https://youtu.be/abcdefghijk"
    private val removed = "https://youtu.be/11111111111"
    private val kept = "https://youtu.be/22222222222"
    private val new = "https://youtu.be/33333333333"

    @Test fun refreshesMembershipAtomicallyWithExistingDownloadsExclusionsAndCustomOrder() {
        val store = TestStore(
            matches = mapOf(
                mediaKey(first) to listOf(candidate(10, first, DownloadState.COMPLETE, "offline-file", quality = "0")),
                mediaKey(second) to listOf(candidate(20, second, DownloadState.RUNNING)),
                mediaKey(failed) to listOf(candidate(30, failed, DownloadState.FAILED)),
            ),
            members = listOf(member(20, second, false), member(40, kept, true), member(50, removed, true)),
            excludedKeys = setOf(mediaKey(removed)),
        )
        val result = SyncPlaylist(store).execute(playlist) { url ->
            assertEquals(playlist.url, url)
            PlaylistSnapshot("Source title", listOf(first, second, failed, removed, new, first)
                .map { PlaylistEntry(mediaKey(it), it, "Video title") }, unavailable = 2)
        }

        assertEquals(setOf(first, second, failed, removed, new).map(::mediaKey).toSet(), store.checkedKeys)
        assertEquals("Source title", store.committedTitle)
        assertEquals(PlaylistSyncResult(listOf(20, 40, 10, 30, 100), 2, 1, 1, 2), result)
        assertEquals(listOf(30L), store.requeued)
        assertEquals(listOf(request(new)), store.inserted)
    }

    @Test fun aClaimThatExpiredBeforeCommitDoesNotInsertDownloads() {
        val store = TestStore(claimActive = false)
        val result = SyncPlaylist(store).execute(playlist) {
            PlaylistSnapshot("Title", listOf(PlaylistEntry(mediaKey(new), new, "Video title")), 0)
        }

        assertNull(result)
        assertTrue(store.inserted.isEmpty())
    }

    private fun request(url: String, quality: String = "320K") =
        MediaRequest(url, "Video title", MediaKind.AUDIO, 0, quality)

    private fun candidate(id: Long, url: String, state: DownloadState, file: String? = null, quality: String = "320K") =
        DownloadCandidate(id, request(url, quality), state, file)

    private fun member(id: Long, url: String, complete: Boolean) = PlaylistMember(id, mediaKey(url), complete)

    private class TestStore(
        private val matches: Map<String, List<DownloadCandidate>> = emptyMap(),
        override val members: List<PlaylistMember> = emptyList(),
        override val excludedKeys: Set<String> = emptySet(),
        private val claimActive: Boolean = true,
    ) : PlaylistSyncStore, PlaylistSyncEditor {
        override val hasCustomOrder = true
        val requeued = mutableListOf<Long>()
        val inserted = mutableListOf<MediaRequest>()
        var checkedKeys = emptySet<String>()
        var committedTitle: String? = null
        private var editing = false

        override fun readableFiles(kind: MediaKind, mediaKeys: Set<String>): Set<String> {
            check(!editing && kind == MediaKind.AUDIO)
            checkedKeys = mediaKeys
            return setOf("offline-file")
        }

        override fun commitSync(id: Long, title: String, edit: (PlaylistSyncEditor) -> PlaylistSyncResult): PlaylistSyncResult? {
            if (!claimActive) return null
            check(id == 1L)
            committedTitle = title
            editing = true
            return edit(this).also { editing = false }
        }

        override fun matching(request: MediaRequest): List<DownloadCandidate> {
            check(editing)
            return matches[mediaKey(request.url)].orEmpty()
        }

        override fun insert(request: MediaRequest): Long {
            check(editing)
            inserted.add(request)
            return 99 + inserted.size.toLong()
        }

        override fun requeue(id: Long, sessionId: String?, height: Int?): Boolean {
            check(editing && sessionId == null && height == null)
            return requeued.add(id)
        }
    }
}

private fun mediaKey(url: String) = url.substringAfterLast('/')
