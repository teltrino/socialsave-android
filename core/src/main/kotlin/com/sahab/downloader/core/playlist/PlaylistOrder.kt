package com.sahab.downloader.core.playlist

fun mergeSyncedPlaylistOrder(previousKeys: List<String>, refreshed: Map<String, Long>): List<Long> {
    val remaining = refreshed.toMutableMap()
    return previousKeys.mapNotNull(remaining::remove) + remaining.values
}

data class PlaylistOrderEdit(val order: List<Long>, val hasSelectedMembers: Boolean)

fun resolvePlaylistOrder(current: List<Long>, requested: List<Long>, replacements: Map<Long, Long>): PlaylistOrderEdit {
    val members = current.toHashSet()
    val selected = requested.mapNotNull { id -> if (id in members) id else replacements[id]?.takeIf(members::contains) }
    return PlaylistOrderEdit((selected + current).distinct(), selected.isNotEmpty())
}
