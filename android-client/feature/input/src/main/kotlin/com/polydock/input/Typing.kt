package com.polydock.input

import com.polydock.protocol.v1.InputAction
import com.polydock.protocol.v1.InputModifier
import com.polydock.protocol.v1.KeyCode

/** The sticky Ctrl, Alt, Shift and Win keys: off, then armed for one key, then held, then off. */
class ModifierKeys {
    enum class Mode { OFF, ARMED, HELD }

    private val modes = HashMap<InputModifier, Mode>()

    fun mode(modifier: InputModifier) = modes[modifier] ?: Mode.OFF

    /** Returns the key event to send, if the press calls for one. */
    fun press(modifier: InputModifier): InputAction? = when (mode(modifier)) {
        Mode.OFF -> {
            modes[modifier] = Mode.ARMED
            null
        }
        Mode.ARMED -> {
            modes[modifier] = Mode.HELD
            InputAction.INPUT_ACTION_DOWN
        }
        Mode.HELD -> {
            modes[modifier] = Mode.OFF
            InputAction.INPUT_ACTION_UP
        }
    }

    /** The armed modifiers as InputModifier bits, which are then off again. */
    fun consume(): Int {
        var bits = 0
        for ((modifier, mode) in modes.entries) {
            if (mode != Mode.ARMED) continue
            bits = bits or modifier.number
            modes[modifier] = Mode.OFF
        }
        return bits
    }

    /** After ReleaseAll, a lost session or leaving the screen. */
    fun reset() = modes.clear()

    companion object {
        fun keyFor(modifier: InputModifier): KeyCode = when (modifier) {
            InputModifier.INPUT_MODIFIER_CONTROL -> KeyCode.KEY_CODE_CONTROL
            InputModifier.INPUT_MODIFIER_ALT -> KeyCode.KEY_CODE_ALT
            InputModifier.INPUT_MODIFIER_SHIFT -> KeyCode.KEY_CODE_SHIFT
            InputModifier.INPUT_MODIFIER_META -> KeyCode.KEY_CODE_META
            else -> KeyCode.KEY_CODE_UNSPECIFIED
        }
    }
}

/** Sends typed text, or a shortcut when a modifier is armed and one letter or digit was typed. */
fun InputModule.type(text: String, modifiers: ModifierKeys) {
    if (text.isEmpty()) return
    val armed = modifiers.consume()
    val single = text.singleOrNull()
    if (armed != 0 && single != null && (single in 'a'..'z' || single in 'A'..'Z' || single in '0'..'9')) {
        shortcut(single, armed)
    } else {
        text(text)
    }
}

/** How to turn what the PC already has, [old], into [new]. */
data class TextEdit(val backspaces: Int, val insert: String)

fun textEdit(old: String, new: String): TextEdit {
    var same = old.commonPrefixWith(new).length
    // A pair that differs only in its second half is replaced whole.
    if (same > 0 && old[same - 1].isHighSurrogate()) same--
    return TextEdit(old.codePointCount(same, old.length), new.substring(same))
}
