package com.polydock.input

import com.polydock.protocol.v1.PointerButton
import org.junit.Assert.assertEquals
import org.junit.Test

class TouchpadEngineTest {
    private val events = ArrayList<String>()
    private val engine = TouchpadEngine(object : TouchpadOutput {
        override fun move(dx: Float, dy: Float) {
            events.add("move ${dx.toInt()} ${dy.toInt()}")
        }

        override fun scroll(x: Float, y: Float) {
            events.add("scroll ${x.toInt()} ${y.toInt()}")
        }

        override fun tap(button: PointerButton) {
            events.add("tap ${button.name.removePrefix("POINTER_BUTTON_")}")
        }
    })

    private fun touch(time: Long, vararg fingers: Finger) = engine.onTouch(fingers.toList(), time)

    @Test
    fun aQuickTouchIsAClick() {
        touch(0, Finger(1, 10f, 10f))
        touch(100)

        assertEquals(listOf("tap LEFT"), events)
    }

    @Test
    fun aQuickTwoFingerTouchIsARightClick() {
        touch(0, Finger(1, 10f, 10f))
        touch(20, Finger(1, 10f, 10f), Finger(2, 60f, 10f))
        touch(60, Finger(2, 60f, 10f))
        touch(90)

        assertEquals(listOf("tap RIGHT"), events)
    }

    @Test
    fun aDragMovesAndNeverClicks() {
        engine.sensitivity = 2f
        touch(0, Finger(1, 0f, 0f))
        touch(10, Finger(1, 10f, 0f))
        touch(20)

        assertEquals(listOf("move 32 0"), events)
    }

    @Test
    fun twoFingersScrollAndTheOneLeftBehindDoesNotMoveThePointer() {
        touch(0, Finger(1, 0f, 100f), Finger(2, 50f, 100f))
        touch(10, Finger(1, 0f, 80f), Finger(2, 50f, 80f))
        touch(20, Finger(1, 0f, 80f))
        touch(30, Finger(1, 40f, 40f))
        touch(40)

        assertEquals(listOf("scroll 0 -80"), events)
    }

    @Test
    fun tapToClickCanBeSwitchedOff() {
        engine.tapToClick = false
        touch(0, Finger(1, 10f, 10f))
        touch(50)

        assertEquals(emptyList<String>(), events)
    }
}
