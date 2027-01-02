package com.polydock.protocol

/** Button bits of [GamepadState] (PROTOCOL.md section 6.1). */
object GamepadButtons {
    const val A = 1 shl 0
    const val B = 1 shl 1
    const val X = 1 shl 2
    const val Y = 1 shl 3
    const val LEFT_SHOULDER = 1 shl 4
    const val RIGHT_SHOULDER = 1 shl 5
    const val BACK = 1 shl 6
    const val START = 1 shl 7
    const val GUIDE = 1 shl 8
    const val LEFT_THUMB = 1 shl 9
    const val RIGHT_THUMB = 1 shl 10
    const val UP = 1 shl 11
    const val DOWN = 1 shl 12
    const val LEFT = 1 shl 13
    const val RIGHT = 1 shl 14
    const val ALL = 0x7FFF
}

/**
 * The CONTROLLER_STATE payload: one Xbox 360 style snapshot. Sticks are signed 16-bit with
 * right and up positive, triggers 0 to 255. Mutable, so a sender or receiver can reuse one.
 */
class GamepadState {
    var sequence = 0L
    var buttons = 0
    var leftTrigger = 0
    var rightTrigger = 0
    var leftX = 0
    var leftY = 0
    var rightX = 0
    var rightY = 0

    /** Writes into a reused buffer of at least [SIZE] bytes. */
    fun write(destination: ByteArray) {
        destination.put(0, sequence, 4)
        destination.put(4, (buttons and GamepadButtons.ALL).toLong(), 2)
        destination.put(6, leftTrigger.toLong(), 1)
        destination.put(7, rightTrigger.toLong(), 1)
        destination.put(8, leftX.toLong(), 2)
        destination.put(10, leftY.toLong(), 2)
        destination.put(12, rightX.toLong(), 2)
        destination.put(14, rightY.toLong(), 2)
    }

    /** False, leaving the fields unchanged, unless the payload is exactly [SIZE] bytes. */
    fun read(payload: ByteArray, length: Int = payload.size): Boolean {
        if (length != SIZE || payload.size < SIZE) return false
        sequence = payload.get(0, 4)
        buttons = payload.get(4, 2).toInt() and GamepadButtons.ALL
        leftTrigger = payload.get(6, 1).toInt()
        rightTrigger = payload.get(7, 1).toInt()
        leftX = signed(payload, 8)
        leftY = signed(payload, 10)
        rightX = signed(payload, 12)
        rightY = signed(payload, 14)
        return true
    }

    private fun signed(payload: ByteArray, offset: Int) = payload.get(offset, 2).toInt().toShort().toInt()

    companion object {
        const val SIZE = 16
    }
}
