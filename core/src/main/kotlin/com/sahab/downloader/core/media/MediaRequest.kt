package com.sahab.downloader.core.media

const val BEST_AVAILABLE_HEIGHT = 0

enum class MediaKind { VIDEO, AUDIO }

data class MediaRequest(
    val url: String,
    val title: String,
    val kind: MediaKind,
    val height: Int = 720,
    val audioQuality: String = "0",
    val socialSessionId: String? = null,
) {
    fun matchesQuality(other: MediaRequest): Boolean = kind == other.kind && when (kind) {
        MediaKind.VIDEO -> height == other.height
        MediaKind.AUDIO -> audioQuality == other.audioQuality
    }
}

enum class DownloadState {
    QUEUED, RUNNING, COMPLETE, FAILED, CANCELED;

    val isInFlight: Boolean get() = this == QUEUED || this == RUNNING
    val isRetryable: Boolean get() = this == FAILED || this == CANCELED
}
