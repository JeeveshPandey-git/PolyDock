package com.polydock.input

import com.polydock.protocol.v1.PointerButton
import kotlin.math.hypot
import kotlin.math.max

/** One finger on the pad, in dp. */
data class Finger(val id: Long, val x: Float, val y: Float)

interface TouchpadOutput {
    fun move(dx: Float, dy: Float)

    fun scroll(x: Float, y: Float)

    fun tap(button: PointerButton)
}

/**
 * Turns touches into pointer events: one finger moves, two scroll, a one-finger tap is a
 * left click and a two-finger tap a right click. Feed it every touch event.
 */
class TouchpadEngine(private val output: TouchpadOutput) {
    var sensitivity = 1f
    var tapToClick = true

    private val origins = HashMap<Long, Finger>()
    private val last = HashMap<Long, Finger>()
    private var startMillis = 0L
    private var fingerCount = 0
    private var moved = false

    /** [fingers] are those still touching; an empty list ends the gesture. */
    fun onTouch(fingers: List<Finger>, timeMillis: Long) {
        if (fingers.isEmpty()) return finish(timeMillis)
        if (last.isEmpty()) startMillis = timeMillis
        fingerCount = max(fingerCount, fingers.size)

        var sumX = 0f
        var sumY = 0f
        var tracked = 0
        for (finger in fingers) {
            val origin = origins.getOrPut(finger.id) { finger }
            if (hypot(finger.x - origin.x, finger.y - origin.y) > SLOP_DP) moved = true
            val previous = last[finger.id] ?: continue
            sumX += finger.x - previous.x
            sumY += finger.y - previous.y
            tracked++
        }
        last.clear()
        fingers.forEach { last[it.id] = it }
        if (!moved || tracked == 0) return

        val dx = sumX / tracked
        val dy = sumY / tracked
        if (fingerCount == 1) {
            output.move(dx * sensitivity * MOTION_GAIN, dy * sensitivity * MOTION_GAIN)
        } else if (fingerCount == 2 && fingers.size == 2) {
            // Content follows the fingers. Wheel units are right and up positive.
            output.scroll(-dx * SCROLL_UNITS_PER_DP, dy * SCROLL_UNITS_PER_DP)
        }
    }

    /** The gesture was taken away: no click. */
    fun cancel() {
        origins.clear()
        last.clear()
        fingerCount = 0
        moved = false
    }

    private fun finish(timeMillis: Long) {
        if (tapToClick && !moved && timeMillis - startMillis <= TAP_MILLIS) {
            when (fingerCount) {
                1 -> output.tap(PointerButton.POINTER_BUTTON_LEFT)
                2 -> output.tap(PointerButton.POINTER_BUTTON_RIGHT)
            }
        }
        cancel()
    }

    companion object {
        const val SCROLL_UNITS_PER_DP = 4f
        private const val MOTION_GAIN = 1.6f
        private const val SLOP_DP = 8f
        private const val TAP_MILLIS = 250L
    }
}
