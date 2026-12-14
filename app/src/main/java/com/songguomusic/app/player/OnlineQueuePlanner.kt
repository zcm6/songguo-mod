package com.songguomusic.app.player

import kotlin.random.Random

/**
 * Remembers the real playback path for a lazy online shuffle queue.
 *
 * A random choice is appended only once. Previous/Next then move a cursor through that path, so
 * going back and forward never draws a different song. A new random bag is filled only after all
 * other items in the current round have been visited.
 */
internal class ShuffleQueueNavigator(
    private val random: Random = Random.Default,
) {
    private var size = 0
    private val history = mutableListOf<Int>()
    private var cursor = -1
    private val remaining = mutableListOf<Int>()

    fun reset(queueSize: Int, currentIndex: Int) {
        clear()
        if (queueSize <= 0 || currentIndex !in 0 until queueSize) return
        size = queueSize
        history += currentIndex
        cursor = 0
        refillRemaining(excluding = currentIndex)
    }

    fun clear() {
        size = 0
        history.clear()
        cursor = -1
        remaining.clear()
    }

    fun next(queueSize: Int, currentIndex: Int): Int {
        if (!ensure(queueSize, currentIndex)) return -1
        if (queueSize == 1) return currentIndex

        if (cursor < history.lastIndex) {
            cursor++
            return history[cursor]
        }

        val next = draw(excluding = currentIndex)
        history += next
        cursor = history.lastIndex
        return next
    }

    fun previous(queueSize: Int, currentIndex: Int): Int {
        if (!ensure(queueSize, currentIndex)) return -1
        if (queueSize == 1) return currentIndex

        if (cursor > 0) {
            cursor--
            return history[cursor]
        }

        // The cursor is already at the beginning of the real playback path. Do not invent a
        // random predecessor and present it as history.
        return currentIndex
    }

    /** Reserve a stable forward neighbour for analysis, including at a new round.
     * Never invent history, advance the cursor, or resurrect a stale queue here. */
    fun reserveNext(queueSize: Int, currentIndex: Int): Int? {
        if (queueSize < 2 || size != queueSize || history.getOrNull(cursor) != currentIndex) return null
        history.getOrNull(cursor + 1)?.let { return it }
        if (remaining.isEmpty()) refillRemaining(excluding = currentIndex)
        return remaining.lastOrNull()
    }

    fun commitReserved(queueSize: Int, currentIndex: Int, expected: Int): Boolean {
        if (reserveNext(queueSize, currentIndex) != expected) return false
        return next(queueSize, currentIndex) == expected
    }

    /** Read the retained path and remaining shuffled bag without advancing either. */
    fun knownNeighbors(queueSize: Int, currentIndex: Int, count: Int): QueueNeighborIndexes {
        if (size != queueSize || count <= 0 || history.getOrNull(cursor) != currentIndex) {
            return QueueNeighborIndexes()
        }
        return QueueNeighborIndexes(
            previous = history.subList((cursor - count).coerceAtLeast(0), cursor).reversed(),
            next = (history.subList(cursor + 1, history.size).asSequence() + remaining.asReversed().asSequence())
                .take(count).toList(),
        )
    }

    /** Records a queue-row selection as a branch in the real playback path. */
    fun select(queueSize: Int, currentIndex: Int, targetIndex: Int): Int {
        if (targetIndex !in 0 until queueSize) return -1
        if (!ensure(queueSize, currentIndex)) {
            reset(queueSize, targetIndex)
            return targetIndex
        }
        if (targetIndex == currentIndex) return currentIndex

        while (history.lastIndex > cursor) history.removeAt(history.lastIndex)
        history += targetIndex
        cursor = history.lastIndex
        remaining.remove(targetIndex)
        return targetIndex
    }

    /** Pins an explicitly requested "play next" item without advancing the current cursor. */
    fun forceNext(queueSize: Int, currentIndex: Int, targetIndex: Int): Int {
        if (targetIndex !in 0 until queueSize) return -1
        if (!ensure(queueSize, currentIndex)) return -1
        if (targetIndex == currentIndex) return currentIndex

        while (history.lastIndex > cursor) history.removeAt(history.lastIndex)
        history += targetIndex
        remaining.remove(targetIndex)
        return targetIndex
    }

    private fun ensure(queueSize: Int, currentIndex: Int): Boolean {
        if (queueSize <= 0 || currentIndex !in 0 until queueSize) {
            clear()
            return false
        }
        if (size != queueSize || cursor !in history.indices || history[cursor] != currentIndex) {
            reset(queueSize, currentIndex)
        }
        return true
    }

    private fun draw(excluding: Int): Int {
        if (remaining.isEmpty()) refillRemaining(excluding)
        return remaining.removeAt(remaining.lastIndex)
    }

    private fun refillRemaining(excluding: Int) {
        remaining.clear()
        remaining += (0 until size).filterNot { it == excluding }
        remaining.shuffle(random)
    }
}

internal data class QueueNeighborIndexes(
    val previous: List<Int> = emptyList(),
    val next: List<Int> = emptyList(),
)

/** Each side stops at a completed loop, so a small queue cannot repeat indefinitely. */
internal fun queueNeighborIndexes(
    queueSize: Int,
    currentIndex: Int,
    count: Int,
    step: (index: Int, forward: Boolean) -> Int,
): QueueNeighborIndexes {
    if (queueSize <= 1 || currentIndex !in 0 until queueSize || count <= 0) return QueueNeighborIndexes()
    fun inDirection(forward: Boolean): List<Int> = buildList {
        var index = currentIndex
        repeat(minOf(count, queueSize - 1)) {
            index = step(index, forward)
            if (index == currentIndex || index !in 0 until queueSize || index in this) return@buildList
            add(index)
        }
    }
    return QueueNeighborIndexes(previous = inDirection(false), next = inDirection(true))
}

/** Plans a small circular warm-up window without ever expanding the whole online queue. */
internal fun onlineQueuePrefetchIndexes(
    queueSize: Int,
    centerIndex: Int,
    forward: Int = 4,
    backward: Int = 1,
): List<Int> {
    if (queueSize <= 1 || centerIndex !in 0 until queueSize) return emptyList()
    return buildList {
        for (offset in 1..forward.coerceAtLeast(0)) add((centerIndex + offset) % queueSize)
        for (offset in 1..backward.coerceAtLeast(0)) {
            add((centerIndex - offset).mod(queueSize))
        }
    }.distinct().filter { it != centerIndex }
}

/** Sequential fallback for an online queue that only exposes its current item to Media3. */
internal fun nextOnlineQueueIndex(
    queueSize: Int,
    currentIndex: Int,
): Int {
    if (queueSize <= 0 || currentIndex !in 0 until queueSize) return -1
    if (queueSize == 1) return currentIndex
    return (currentIndex + 1) % queueSize
}
