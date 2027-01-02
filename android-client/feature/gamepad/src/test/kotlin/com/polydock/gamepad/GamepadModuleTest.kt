package com.polydock.gamepad

import com.polydock.module.ModuleHost
import com.polydock.module.ModuleSession
import com.polydock.protocol.GamepadButtons
import com.polydock.protocol.GamepadState
import com.polydock.protocol.StreamType
import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.GamepadDriverState
import com.polydock.protocol.v1.GamepadMessage
import com.polydock.protocol.v1.GamepadRumble
import com.polydock.protocol.v1.GamepadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GamepadModuleTest {
    /** Records both routes in one list, so their order can be checked. */
    private class FakeSession : ModuleSession {
        val sent = ArrayList<String>()
        override val sessionId = 7L
        override var isOpen = true

        override fun send(message: Envelope) {
            if (message.hasGamepad()) sent.add(message.gamepad.eventCase.name)
        }

        override fun sendDatagram(
            streamType: StreamType,
            streamId: Int,
            flags: Int,
            payload: ByteArray,
            offset: Int,
            length: Int,
        ) {
            val state = GamepadState()
            assertTrue(state.read(payload.copyOfRange(offset, offset + length)))
            sent.add("state ${state.sequence} ${state.buttons} ${state.leftX} ${state.rightTrigger}")
        }
    }

    private var now = 0L
    private val module = GamepadModule(threaded = false, clockNanos = { now })
    private val host = ModuleHost().apply { register(module) }
    private val session = FakeSession()
    private val rumbles = ArrayList<String>()

    private fun open() {
        module.onRumble = { large, small -> rumbles.add("$large $small") }
        host.openSession(session)
    }

    private fun receive(build: GamepadMessage.Builder.() -> Unit, on: FakeSession = session) {
        val message = Envelope.newBuilder().setGamepad(GamepadMessage.newBuilder().apply(build)).build()
        assertTrue(host.dispatchControl(on, message))
    }

    private fun status(state: GamepadDriverState, on: FakeSession = session) =
        receive({ setStatus(GamepadStatus.newBuilder().setState(state).setEnabled(true)) }, on)

    private fun openAttached() {
        open()
        module.attach()
        status(GamepadDriverState.GAMEPAD_DRIVER_STATE_ATTACHED)
        module.drain()
        session.sent.clear()
    }

    @Test
    fun readyFromThePcAttachesWhileTheScreenIsOpen() {
        module.attach()
        open()

        status(GamepadDriverState.GAMEPAD_DRIVER_STATE_READY)
        module.drain()

        assertEquals(listOf("ATTACH"), session.sent)
    }

    @Test
    fun stateIsSentOnChangeAndRepeatedWithRisingSequence() {
        openAttached()

        module.leftStick(1f, 0f)
        module.rightTrigger(255)
        module.drain()
        module.drain()
        now += GamepadModule.REPEAT_NANOS
        module.drain()

        assertEquals(listOf("state 2 0 32767 255", "state 3 0 32767 255"), session.sent)
    }

    @Test
    fun aVeryShortTapIsStillSent() {
        openAttached()

        module.button(GamepadButtons.A, true)
        module.button(GamepadButtons.A, false)
        module.drain()
        now += GamepadModule.REPEAT_NANOS
        module.drain()

        assertEquals(listOf("state 2 1 0 0", "state 3 0 0 0"), session.sent)
    }

    @Test
    fun leavingTheScreenSendsNeutralThenDetach() {
        openAttached()
        module.button(GamepadButtons.B, true)

        module.detach()
        module.drain()
        now += GamepadModule.REPEAT_NANOS
        module.drain()

        assertEquals(listOf("state 2 0 0 0", "DETACH"), session.sent)
        assertEquals("0 0", rumbles.last())
    }

    @Test
    fun aLostSessionStopsSendingAndRumbleAndAttachesAgainLater() {
        openAttached()

        host.closeSession(session)
        module.drain()

        assertTrue(session.sent.isEmpty())
        assertEquals("0 0", rumbles.last())
        assertEquals(GamepadPeerState(), module.state)

        val next = FakeSession()
        host.openSession(next)
        status(GamepadDriverState.GAMEPAD_DRIVER_STATE_READY, next)
        module.drain()
        assertEquals(listOf("ATTACH"), next.sent)
    }

    @Test
    fun rumbleReachesThePhoneAndAMissingDriverSendsNoState() {
        open()
        module.attach()
        status(GamepadDriverState.GAMEPAD_DRIVER_STATE_DRIVER_MISSING)
        receive({ setRumble(GamepadRumble.newBuilder().setLargeMotor(200).setSmallMotor(5)) })
        module.leftStick(1f, 1f)
        module.drain()

        assertEquals("200 5", rumbles.last())
        assertEquals(listOf("ATTACH"), session.sent)
        assertEquals(GamepadDriverState.GAMEPAD_DRIVER_STATE_DRIVER_MISSING, module.state.driver)
    }
}
