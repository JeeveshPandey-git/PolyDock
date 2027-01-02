package com.polydock.protocol

import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.GamepadAttach
import com.polydock.protocol.v1.GamepadDetach
import com.polydock.protocol.v1.GamepadDriverState
import com.polydock.protocol.v1.GamepadMessage
import com.polydock.protocol.v1.GamepadRumble
import com.polydock.protocol.v1.GamepadStatus
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GamepadVectorTest {
    private val golden = Vectors.gamepad

    private fun wrap(build: GamepadMessage.Builder.() -> Unit): Envelope =
        Envelope.newBuilder().setGamepad(GamepadMessage.newBuilder().apply(build)).build()

    private val messages = mapOf(
        "attach" to wrap { setAttach(GamepadAttach.getDefaultInstance()) },
        "detach" to wrap { setDetach(GamepadDetach.getDefaultInstance()) },
        "attached" to wrap {
            setStatus(
                GamepadStatus.newBuilder()
                    .setState(GamepadDriverState.GAMEPAD_DRIVER_STATE_ATTACHED)
                    .setEnabled(true)
                    .setCapabilities(3),
            )
        },
        "missing" to wrap {
            setStatus(
                GamepadStatus.newBuilder()
                    .setState(GamepadDriverState.GAMEPAD_DRIVER_STATE_DRIVER_MISSING)
                    .setEnabled(true)
                    .setReason("ViGEmBus driver not detected"),
            )
        },
        "rumble" to wrap { setRumble(GamepadRumble.newBuilder().setLargeMotor(255).setSmallMotor(64)) },
    )

    @Test
    fun messagesMatchTheGoldenBytes() {
        for ((name, message) in messages) {
            assertArrayEquals(name, golden.bytes(name), message.toByteArray())
            assertEquals(name, message, Envelope.parseFrom(golden.bytes(name)))
        }
    }

    @Test
    fun controllerStateMatchesTheGoldenBytes() {
        for (name in listOf("mixed", "extremes", "neutral")) {
            fun field(key: String) = golden.number("$name.$key")
            val state = GamepadState().apply {
                sequence = field("sequence")
                buttons = field("buttons").toInt()
                leftTrigger = field("leftTrigger").toInt()
                rightTrigger = field("rightTrigger").toInt()
                leftX = field("leftX").toInt()
                leftY = field("leftY").toInt()
                rightX = field("rightX").toInt()
                rightY = field("rightY").toInt()
            }
            val written = ByteArray(GamepadState.SIZE)
            state.write(written)
            assertArrayEquals(name, golden.bytes("$name.payload"), written)

            val read = GamepadState()
            assertTrue(read.read(written))
            assertEquals(name, fields(state), fields(read))
        }
    }

    @Test
    fun aWrongLengthIsRefused() {
        assertFalse(GamepadState().read(ByteArray(GamepadState.SIZE - 1)))
        assertFalse(GamepadState().read(ByteArray(GamepadState.SIZE + 1)))
    }

    private fun fields(state: GamepadState) = with(state) {
        listOf<Any>(sequence, buttons, leftTrigger, rightTrigger, leftX, leftY, rightX, rightY)
    }
}
