package com.polydock.transport

import java.net.InetAddress

/** Which addresses the phone is willing to try. */
object HostAddresses {
    /** USB mode: `adb reverse` makes the PC's port appear on the phone's loopback. */
    const val LOOPBACK = "127.0.0.1"

    private val IPV4 = Regex("""(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})""")
    private val IPV6 = Regex("""[0-9a-fA-F.]*:[0-9a-fA-F:.]*""")

    /** On Wi-Fi, what discovery sees now comes before what was stored at pairing. */
    fun candidates(usb: Boolean, discovered: List<String>, stored: List<String>): List<String> =
        if (usb) {
            listOf(LOOPBACK)
        } else {
            (discovered + stored).filter { it != LOOPBACK && isLocal(it) }.distinct()
        }

    /**
     * True for an IP literal on a local network, the same ranges the PC accepts.
     * Never looks a name up.
     */
    fun isLocal(address: String): Boolean {
        val literal = address.substringBefore('%')
        if (IPV6.matches(literal)) {
            val parsed = runCatching { InetAddress.getByName(literal) }.getOrNull() ?: return false
            return parsed.isLoopbackAddress || parsed.isLinkLocalAddress ||
                (parsed.address.size == 16 && parsed.address[0].toInt() and 0xFE == 0xFC)
        }
        val parts = IPV4.matchEntire(literal)?.groupValues?.drop(1)?.map { it.toInt() } ?: return false
        if (parts.any { it > 255 }) return false
        val (a, b) = parts
        return a == 127 || a == 10 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 169 && b == 254) ||
            (a == 100 && b in 64..127)
    }
}
