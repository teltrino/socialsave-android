package com.sahab.downloader

import android.content.Context
import com.sahab.downloader.core.playback.PlaybackBookmarkStore
import com.sahab.downloader.core.playback.PlaybackBookmarks

internal fun androidPlaybackBookmarks(context: Context) = PlaybackBookmarks(PreferencesPlaybackBookmarkStore(context))

private class PreferencesPlaybackBookmarkStore(context: Context) : PlaybackBookmarkStore {
    private val preferences = context.getSharedPreferences("playback-bookmarks", Context.MODE_PRIVATE)

    override fun position(id: Long): Long = preferences.getLong("position:$id", 0)
    override fun completed(id: Long): Boolean = preferences.getBoolean("finished:$id", false)
    override fun latest(): Long = preferences.getLong("latest", 0)

    override fun saveCheckpoint(id: Long, position: Long) {
        preferences.edit().putLong("position:$id", position).putBoolean("finished:$id", false)
            .apply { if (position > 0) putLong("latest", id) }.apply()
    }

    override fun markCompleted(id: Long) {
        preferences.edit().remove("position:$id").putBoolean("finished:$id", true)
            .apply { if (latest() == id) remove("latest") }.apply()
    }

    override fun forget(id: Long) {
        preferences.edit().remove("position:$id").remove("finished:$id")
            .apply { if (latest() == id) remove("latest") }.apply()
    }
}
