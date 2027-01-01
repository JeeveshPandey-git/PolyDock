package com.polydock.input

import com.polydock.module.ModuleHost
import com.polydock.module.ModuleSession
import com.polydock.protocol.PointerMotion
import com.polydock.protocol.StreamType
import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.InputAction
import com.polydock.protocol.v1.InputMessage
import com.polydock.protocol.v1.InputModifier
import com.polydock.protocol.v1.InputState
import com.polydock.protocol.v1.PointerButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InputModuleTest {
    /** Records both routes in one list, so their order can be checked. */
    private class FakeSession : ModuleSession {
        val sent = ArrayList<String>()
        val messages = ArrayList<Envelope>()
        override val sessionId = 7L
        override var isOpen = true

        override fun send(message: Envelope) {
            if (!message.hasInput()) return
            messages.add(message)
            sent.add(message.input.eventCase.name)
        }

        override fun sendDatagram(
            streamType: StreamType,
            streamId: Int,
            flags: Int,
            payload: ByteArray,
            offset: Int,
            length: Int,
        ) {
            val motion = PointerMotion.read(payload.copyOfRange(offset, offset + length))!!
            sent.add("motion ${motion.joinToString(" ")}")
        }
    }

    private val module = InputModule(threaded = false)
    private val host = ModuleHost().apply { register(module) }
    private val session = FakeSession()

    private fun open() = host.openSession(session)

    @Test
    fun motionIsAddedTogetherAndSentBeforeALaterClick() {
        open()

        module.move(0.5f, -1f)
        module.move(1f, -1f)
        module.button(PointerButton.POINTER_BUTTON_LEFT, InputAction.INPUT_ACTION_TAP)
        module.scroll(0f, -120f)
        module.drain()

        assertEquals(listOf("motion 24 -32 0 0", "POINTER_BUTTON", "motion 0 0 0 -120"), session.sent)
    }

    @Test
    fun aFractionIsKeptForTheNextPacket() {
        open()

        module.move(0.05f, 0f)
        module.drain()
        module.move(0.05f, 0f)
        module.drain()

        assertEquals(listOf("motion 1 0 0 0"), session.sent)
    }

    @Test
    fun thePcStateReachesTheScreensThroughTheHost() {
        val seen = ArrayList<InputPeerState>()
        module.onStateChanged = { seen.add(it) }
        open()
        val state = InputState.newBuilder().setEnabled(true).setCapabilities(31)
        val message = Envelope.newBuilder().setInput(InputMessage.newBuilder().setState(state)).build()

        assertTrue(host.dispatchControl(session, message))

        assertEquals(InputPeerState(7, true, 31), module.state)
        assertEquals(module.state, seen.last())
    }

    @Test
    fun losingTheSessionDropsWhatWasNotSent() {
        open()
        module.move(10f, 10f)
        module.button(PointerButton.POINTER_BUTTON_LEFT, InputAction.INPUT_ACTION_DOWN)

        host.closeSession(session)
        module.drain()
        module.releaseAll()
        module.drain()

        assertTrue(session.sent.isEmpty())
        assertFalse(module.state.attached)

        val next = FakeSession()
        host.openSession(next)
        module.drain()
        assertTrue(next.sent.isEmpty())
    }

    @Test
    fun longTextIsSplitWithoutBreakingACharacter() {
        open()
        val text = "a".repeat(499) + "😀" + "b"

        module.text(text)
        module.drain()

        val chunks = session.messages.map { it.input.text.text }
        assertEquals(listOf(499, 3), chunks.map { it.length })
        assertEquals(text, chunks.joinToString(""))
    }

    @Test
    fun anArmedModifierMakesAShortcutOnce() {
        open()
        val modifiers = ModifierKeys()
        assertNull(modifiers.press(InputModifier.INPUT_MODIFIER_CONTROL))

        module.type("c", modifiers)
        module.type("c", modifiers)
        module.drain()

        assertEquals(listOf("KEY", "TEXT"), session.sent)
        assertEquals(InputModifier.INPUT_MODIFIER_CONTROL.number, session.messages[0].input.key.modifiers)
    }

    @Test
    fun aModifierIsArmedThenHeldThenReleased() {
        val modifiers = ModifierKeys()
        val alt = InputModifier.INPUT_MODIFIER_ALT

        assertNull(modifiers.press(alt))
        assertEquals(InputAction.INPUT_ACTION_DOWN, modifiers.press(alt))
        assertEquals(0, modifiers.consume())
        assertEquals(ModifierKeys.Mode.HELD, modifiers.mode(alt))
        assertEquals(InputAction.INPUT_ACTION_UP, modifiers.press(alt))
        assertEquals(ModifierKeys.Mode.OFF, modifiers.mode(alt))
    }

    @Test
    fun liveTypingSendsOnlyWhatChanged() {
        assertEquals(TextEdit(0, "c"), textEdit("ab", "abc"))
        assertEquals(TextEdit(2, "he"), textEdit("teh", "the"))
        assertEquals(TextEdit(1, ""), textEdit("a😀", "a"))
        assertEquals(TextEdit(1, "😁"), textEdit("😀", "😁"))
    }
}
