package com.polydock.protocol

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayWindowTest {
    @Test
    fun acceptsEachSequenceOnceEvenOutOfOrder() {
        val window = ReplayWindow()

        assertTrue(window.tryAccept(5))
        assertTrue(window.tryAccept(3))
        assertTrue(window.tryAccept(4))
        assertFalse(window.tryAccept(3))
        assertFalse(window.tryAccept(5))
    }

    @Test
    fun remembersExactly1024Packets() {
        val window = ReplayWindow()
        assertTrue(window.tryAccept(2000))

        assertTrue(window.tryAccept(2000L - 1023))
        assertFalse(window.tryAccept(2000L - 1024))
    }

    @Test
    fun reusesSlotsCleanlyAfterTheWindowAdvances() {
        val window = ReplayWindow()
        for (sequence in 0L until 1024L) assertTrue(window.tryAccept(sequence))

        assertTrue(window.tryAccept(1500))

        assertTrue(window.tryAccept(1030))  // shares a slot with 6, which was seen
        assertFalse(window.tryAccept(1000)) // still inside the window and already seen
    }

    @Test
    fun survivesAJumpFarPastTheWindow() {
        val window = ReplayWindow()
        window.tryAccept(1)

        assertTrue(window.tryAccept(1_000_000))
        assertTrue(window.tryAccept(999_425)) // would share a slot with 1
        assertFalse(window.tryAccept(1))
    }
}
