package com.polydock.protocol

import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.InputAction
import com.polydock.protocol.v1.InputKey
import com.polydock.protocol.v1.InputMessage
import com.polydock.protocol.v1.InputModifier
import com.polydock.protocol.v1.InputPointerButton
import com.polydock.protocol.v1.InputPresentation
import com.polydock.protocol.v1.InputReleaseAll
import com.polydock.protocol.v1.InputState
import com.polydock.protocol.v1.InputText
import com.polydock.protocol.v1.KeyCode
import com.polydock.protocol.v1.PointerButton
import com.polydock.protocol.v1.PresentationAction
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InputVectorTest {
    private val golden = Vectors.input

    private fun wrap(build: InputMessage.Builder.() -> Unit): Envelope =
        Envelope.newBuilder().setInput(InputMessage.newBuilder().apply(build)).build()

    private val messages = mapOf(
        "button" to wrap {
            setPointerButton(
                InputPointerButton.newBuilder()
                    .setButton(PointerButton.POINTER_BUTTON_LEFT)
                    .setAction(InputAction.INPUT_ACTION_DOWN),
            )
        },
        "key" to wrap {
            setKey(
                InputKey.newBuilder()
                    .setCharacter('c'.code)
                    .setAction(InputAction.INPUT_ACTION_TAP)
                    .setModifiers(InputModifier.INPUT_MODIFIER_CONTROL.number),
            )
        },
        "special" to wrap {
            setKey(InputKey.newBuilder().setKey(KeyCode.KEY_CODE_ESCAPE).setAction(InputAction.INPUT_ACTION_TAP))
        },
        "text" to wrap { setText(InputText.newBuilder().setText("Hi é😀\n")) },
        "presentation" to wrap {
            setPresentation(InputPresentation.newBuilder().setAction(PresentationAction.PRESENTATION_ACTION_NEXT))
        },
        "releaseAll" to wrap { setReleaseAll(InputReleaseAll.getDefaultInstance()) },
        "state" to wrap { setState(InputState.newBuilder().setEnabled(true).setCapabilities(31)) },
    )

    @Test
    fun messagesMatchTheGoldenBytes() {
        for ((name, message) in messages) {
            assertArrayEquals(name, golden.bytes(name), message.toByteArray())
            assertEquals(name, message, Envelope.parseFrom(golden.bytes(name)))
        }
    }

    @Test
    fun pointerMotionMatchesTheGoldenBytes() {
        for (name in listOf("motion", "extremes")) {
            val values = IntArray(4) {
                golden.number("$name.${listOf("dx", "dy", "scrollX", "scrollY")[it]}").toInt()
            }
            val written = ByteArray(PointerMotion.SIZE)
            PointerMotion.write(written, values[0], values[1], values[2], values[3])

            assertArrayEquals(name, golden.bytes("$name.payload"), written)
            assertArrayEquals(name, values, PointerMotion.read(written))
        }
    }

    @Test
    fun pointerMotionOfTheWrongLengthIsRefused() {
        assertNull(PointerMotion.read(ByteArray(PointerMotion.SIZE - 1)))
        assertNull(PointerMotion.read(ByteArray(PointerMotion.SIZE + 1)))
    }
}
