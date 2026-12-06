package com.sahab.downloader.core.playback

interface PlaybackBookmarkStore {
    fun position(id: Long): Long
    fun completed(id: Long): Boolean
    fun latest(): Long
    fun saveCheckpoint(id: Long, position: Long)
    fun markCompleted(id: Long)
    fun forget(id: Long)
}

class PlaybackBookmarks(private val store: PlaybackBookmarkStore) {
    fun position(id: Long): Long = store.position(id)
    fun completed(id: Long): Boolean = store.completed(id)
    fun latest(): Long = store.latest()
    fun save(id: Long, position: Long) = store.saveCheckpoint(id, position.takeIf { it >= 3_000 } ?: 0)
    fun finish(id: Long) = store.markCompleted(id)
    fun forget(id: Long) = store.forget(id)
}
