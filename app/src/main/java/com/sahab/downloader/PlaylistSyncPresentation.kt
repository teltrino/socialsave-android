package com.sahab.downloader

import com.sahab.downloader.core.playlist.PlaylistSyncResult

internal fun PlaylistSyncResult?.syncMessage(): String {
    if (this == null) return "Playlist sync was interrupted"
    return buildList {
        if (queued > 0) add("$queued added to queue")
        if (saved > 0) add("$saved already offline")
        if (waiting > 0) add("$waiting already in queue")
        if (unavailable > 0) add("$unavailable unavailable")
    }.joinToString(" · ").ifBlank { "No downloadable items found" }
}
