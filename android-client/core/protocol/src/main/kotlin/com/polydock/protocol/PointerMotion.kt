package com.polydock.protocol

/**
 * The POINTER_MOTION payload (PROTOCOL.md section 6.2). Motion is in 1/16 pixel with right
 * and down positive. Scroll is in wheel units (120 per notch) with right and up positive.
 */
object PointerMotion {
    const val SIZE = 8
    const val UNITS_PER_PIXEL = 16

    /** Writes into a reused buffer. Values outside a signed 16-bit range are a caller error. */
    fun write(destination: ByteArray, dx: Int, dy: Int, scrollX: Int, scrollY: Int) {
        destination.put(0, dx.toLong(), 2)
        destination.put(2, dy.toLong(), 2)
        destination.put(4, scrollX.toLong(), 2)
        destination.put(6, scrollY.toLong(), 2)
    }

    /** dx, dy, scrollX, scrollY, or null unless the payload is exactly [SIZE] bytes. */
    fun read(payload: ByteArray, length: Int = payload.size): IntArray? {
        if (length != SIZE || payload.size < SIZE) return null
        return IntArray(4) { payload.get(it * 2, 2).toInt().toShort().toInt() }
    }
}
