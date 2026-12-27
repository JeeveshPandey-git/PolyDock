package com.polydock.protocol

/** Sliding window over the last 1024 sequence numbers of one stream. */
class ReplayWindow {
    private val seen = LongArray(SIZE / 64)
    private var highest = 0L
    private var started = false

    /** True the first time a sequence number inside the window is offered. */
    fun tryAccept(sequence: Long): Boolean {
        if (!started || sequence > highest) {
            val advance = if (started) sequence - highest else SIZE.toLong()
            if (advance >= SIZE) {
                seen.fill(0)
            } else {
                // Free the slots that now belong to newer sequence numbers.
                for (step in 1..advance) clear(highest + step)
            }
            started = true
            highest = sequence
            mark(sequence)
            return true
        }

        if (highest - sequence >= SIZE || isMarked(sequence)) return false

        mark(sequence)
        return true
    }

    // A Long shift uses only the low six bits of the distance, so bit(n) wraps every 64.
    private fun word(sequence: Long) = (sequence % SIZE / 64).toInt()

    private fun bit(sequence: Long) = 1L shl sequence.toInt()

    private fun isMarked(sequence: Long) = seen[word(sequence)] and bit(sequence) != 0L

    private fun mark(sequence: Long) {
        seen[word(sequence)] = seen[word(sequence)] or bit(sequence)
    }

    private fun clear(sequence: Long) {
        seen[word(sequence)] = seen[word(sequence)] and bit(sequence).inv()
    }

    companion object {
        const val SIZE = 1024
    }
}
