package com.sahab.downloader.core.playlist

import com.sahab.downloader.core.download.DownloadEntries
import com.sahab.downloader.core.media.DownloadState
import com.sahab.downloader.core.media.MediaKind
import com.sahab.downloader.core.media.MediaRequest

data class PlaylistEntry(val mediaKey: String, val url: String, val title: String)
data class PlaylistSnapshot(val title: String, val entries: List<PlaylistEntry>, val unavailable: Int)
data class LinkedPlaylist(val id: Long, val url: String, val kind: MediaKind, val height: Int, val audioQuality: String)
data class PlaylistMember(val id: Long, val mediaKey: String, val isComplete: Boolean)
data class PlaylistSyncResult(val jobIds: List<Long>, val queued: Int, val saved: Int, val waiting: Int, val unavailable: Int)

fun interface PlaylistSource {
    fun read(url: String): PlaylistSnapshot
}

interface PlaylistSyncEditor : DownloadEntries {
    val members: List<PlaylistMember>
    val excludedKeys: Set<String>
    val hasCustomOrder: Boolean
}

interface PlaylistSyncStore {
    fun readableFiles(kind: MediaKind, mediaKeys: Set<String>): Set<String>

    // Apply membership and queue changes together, and return null if the claim expired.
    fun commitSync(id: Long, title: String, edit: (PlaylistSyncEditor) -> PlaylistSyncResult): PlaylistSyncResult?
}

class SyncPlaylist(private val store: PlaylistSyncStore) {
    fun execute(playlist: LinkedPlaylist, source: PlaylistSource): PlaylistSyncResult? {
        val snapshot = source.read(playlist.url)
        val entries = snapshot.entries.distinctBy(PlaylistEntry::mediaKey)
        val available = store.readableFiles(playlist.kind, entries.mapTo(mutableSetOf(), PlaylistEntry::mediaKey))
        return store.commitSync(playlist.id, snapshot.title) { editor ->
            var queued = 0
            var saved = 0
            var waiting = 0
            val refreshed = linkedMapOf<String, Long>()
            for ((key, url, title) in entries) {
                if (key in editor.excludedKeys) continue
                val request = MediaRequest(url, title, playlist.kind, playlist.height, playlist.audioQuality)
                val matches = editor.matching(request)
                val offline = matches.firstOrNull { it.state == DownloadState.COMPLETE && it.fileReference in available }
                val pending = matches.firstOrNull {
                    it.state.isInFlight && it.request.socialSessionId == null && it.request.matchesQuality(request)
                }
                refreshed[key] = when {
                    offline != null -> offline.id.also { saved++ }
                    pending != null -> pending.id.also { waiting++ }
                    else -> {
                        val reusable = matches.firstOrNull {
                            it.request.matchesQuality(request) && (it.state.isRetryable ||
                                (it.state == DownloadState.COMPLETE && it.fileReference !in available))
                        }
                        queued++
                        if (reusable == null) editor.insert(request) else {
                            check(editor.requeue(reusable.id))
                            reusable.id
                        }
                    }
                }
            }
            for (member in editor.members) {
                if (member.isComplete && member.mediaKey !in editor.excludedKeys) {
                    refreshed.putIfAbsent(member.mediaKey, member.id)
                }
            }
            val previousKeys = if (editor.hasCustomOrder) editor.members.map(PlaylistMember::mediaKey) else emptyList()
            PlaylistSyncResult(mergeSyncedPlaylistOrder(previousKeys, refreshed), queued, saved, waiting, snapshot.unavailable)
        }
    }
}
