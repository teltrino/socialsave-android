package com.sahab.downloader

import android.content.Context

internal class PlaybackBookmarks(context: Context) {
    private val preferences = context.getSharedPreferences("playback-bookmarks", Context.MODE_PRIVATE)

    fun position(id: Long): Long = preferences.getLong("position:$id", 0)
    fun completed(id: Long): Boolean = preferences.getBoolean("finished:$id", false)
    fun latest(): Long = preferences.getLong("latest", 0)

    fun save(id: Long, position: Long) {
        val checkpoint = position.coerceAtLeast(0).takeIf { it >= 3_000 } ?: 0
        preferences.edit().putLong("position:$id", checkpoint).putBoolean("finished:$id", false)
            .apply { if (checkpoint > 0) putLong("latest", id) }.apply()
    }

    fun finish(id: Long) {
        preferences.edit().remove("position:$id").putBoolean("finished:$id", true)
            .apply { if (latest() == id) remove("latest") }.apply()
    }

    fun forget(id: Long) {
        preferences.edit().remove("position:$id").remove("finished:$id")
            .apply { if (latest() == id) remove("latest") }.apply()
    }
}
