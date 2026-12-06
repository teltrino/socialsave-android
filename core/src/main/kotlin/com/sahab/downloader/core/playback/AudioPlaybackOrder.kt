package com.sahab.downloader.core.playback

import kotlin.random.Random

enum class AudioRepeatMode {
    OFF, ALL, ONE;

    fun next(): AudioRepeatMode = entries[(ordinal + 1) % entries.size]
}

class AudioPlaybackOrder(private val random: Random = Random.Default) {
    private var source = emptyList<Long>()
    private var queue = emptyList<Long>()

    var currentId: Long? = null
        private set
    var shuffled: Boolean = false
        private set

    val currentIsMember: Boolean get() = currentId in source

    fun start(ids: List<Long>, preferredId: Long, shuffle: Boolean) {
        source = ids.distinct()
        currentId = preferredId.takeIf { it in source } ?: source.firstOrNull()
        shuffled = shuffle
        val first = currentId
        queue = if (shuffle && first != null) listOf(first) + source.filterNot { it == first }.shuffled(random) else source
    }

    fun select(id: Long): Boolean {
        if (id !in queue) return false
        val detached = currentId?.takeIf { it != id && it !in source }
        if (detached != null) queue = queue.filterNot { it == detached }
        currentId = id
        return true
    }

    fun setShuffle(enabled: Boolean) {
        if (shuffled == enabled) return
        shuffled = enabled
        if (enabled) {
            val prefix = queue.take(queue.indexOf(currentId) + 1)
            val included = prefix.toHashSet()
            queue = prefix + source.filterNot(included::contains).shuffled(random)
        } else {
            restoreSourceOrder()
        }
    }

    fun replace(ids: List<Long>) {
        source = ids.distinct()
        if (shuffled) {
            val members = source.toHashSet()
            val retained = queue.filter { it in members || it == currentId }
            val seen = retained.toHashSet()
            queue = retained + source.filterNot(seen::contains).shuffled(random)
        } else {
            restoreSourceOrder()
        }
    }

    private fun restoreSourceOrder() {
        val current = currentId
        if (current == null || current in source) {
            queue = source
            return
        }
        // A removed track finishes playing in its previous slot, then leaves the queue.
        val previousIndex = queue.indexOf(current).coerceAtLeast(0)
        val members = source.toHashSet()
        val next = queue.asSequence().drop(previousIndex + 1).firstOrNull { it in members }
        val newIndex = next?.let(source::indexOf) ?: previousIndex.coerceAtMost(source.size)
        queue = source.toMutableList().apply { add(newIndex, current) }
    }

    fun following(direction: Int, wrap: Boolean): Sequence<Long> {
        val snapshot = queue
        val position = snapshot.indexOf(currentId)
        if (position < 0) return emptySequence()
        val count = when {
            wrap -> snapshot.lastIndex
            direction > 0 -> snapshot.lastIndex - position
            else -> position
        }
        return (1..count).asSequence().map { offset ->
            snapshot[(position + offset * direction + snapshot.size) % snapshot.size]
        }
    }

    fun afterCompletion(repeat: AudioRepeatMode): Long? {
        val next = following(1, wrap = repeat == AudioRepeatMode.ALL).firstOrNull()
        return if (currentIsMember && (repeat == AudioRepeatMode.ONE || (repeat == AudioRepeatMode.ALL && next == null))) {
            currentId
        } else next
    }

    fun clear() {
        source = emptyList()
        queue = emptyList()
        currentId = null
    }
}
