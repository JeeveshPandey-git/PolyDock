package com.polydock.app.discovery

import com.polydock.transport.HostAddresses

/** A PC seen through DNS-SD. Nothing here is trusted until a session authenticates. */
data class DiscoveredPc(
    val serverId: String,
    val name: String,
    /** Local addresses, IPv4 first. */
    val addresses: List<String>,
    val port: Int,
    /** Null if the PC did not advertise a readable one. */
    val protocolVersion: Int?,
    val versionName: String,
    /** Null when the PC advertises none, or an unusable one. */
    val udpPort: Int? = null,
) {
    companion object {
        private val ID = Regex("[A-Za-z0-9_-]{1,64}")

        /** Null when the record lacks what is needed to connect. */
        fun from(
            name: String,
            attributes: Map<String, ByteArray?>,
            addresses: List<String>,
            port: Int,
        ): DiscoveredPc? {
            fun text(key: String) = attributes[key]?.toString(Charsets.UTF_8)

            val id = text("id")?.takeIf { ID.matches(it) } ?: return null
            val local = HostAddresses.candidates(usb = false, discovered = addresses, stored = emptyList())
                .sortedBy { ':' in it }
            if (local.isEmpty() || port !in 1..65535) return null

            return DiscoveredPc(
                id,
                printable(name).take(64),
                local,
                port,
                text("pv")?.toIntOrNull(),
                printable(text("ver").orEmpty()).take(32),
                text("udp")?.toIntOrNull()?.takeIf { it in 1..65535 },
            )
        }

        // Format characters include the bidirectional overrides that can disguise a name.
        private fun printable(text: String) =
            text.filter { !it.isISOControl() && it.category != CharCategory.FORMAT }
    }
}
