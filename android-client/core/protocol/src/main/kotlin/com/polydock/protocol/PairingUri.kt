package com.polydock.protocol

import java.util.Base64

/** Default ports (PROTOCOL.md section 1). */
object PolyDockPorts {
    const val TCP = 47810
    const val UDP = 47811
}

/** The text inside the pairing QR code (PROTOCOL.md section 3.1). */
class PairingUri(
    val protocolVersion: Int,
    val serverId: String,
    /** IP address literals, possibly none. */
    val addresses: List<String>,
    val port: Int,
    val fingerprint: ByteArray,
    val secret: ByteArray,
) {
    companion object {
        private const val PREFIX = "polydock://pair?"
        private val ID = Regex("[A-Za-z0-9_-]{1,64}")
        private val IPV4 = Regex("""((25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(25[0-5]|2[0-4]\d|1?\d?\d)""")
        private val IPV6 = Regex("""[0-9a-fA-F.]*:[0-9a-fA-F:.]*""")

        /** Null for anything that is not a well-formed pairing code. */
        fun parse(text: String): PairingUri? {
            if (!text.startsWith(PREFIX)) return null

            val values = HashMap<String, String>()
            for (part in text.removePrefix(PREFIX).split('&')) {
                val split = part.indexOf('=')
                if (split <= 0 || values.put(part.substring(0, split), part.substring(split + 1)) != null) return null
            }

            val version = number(values["v"]) ?: return null
            val port = number(values["p"])?.takeIf { it in 1..65535 } ?: return null
            val id = values["id"]?.takeIf { ID.matches(it) } ?: return null
            val addresses = (values["h"] ?: return null).split(',').filter { it.isNotEmpty() }
            // Literals only: a host name here would make the phone ask DNS where to connect.
            if (!addresses.all { IPV4.matches(it) || IPV6.matches(it) }) return null
            val fingerprint = base64Url(values["fp"], SessionAuth.FINGERPRINT_SIZE) ?: return null
            val secret = base64Url(values["s"], PairingCrypto.QR_SECRET_SIZE) ?: return null

            return PairingUri(version, id, addresses, port, fingerprint, secret)
        }

        private fun number(text: String?): Int? =
            text?.takeIf { value -> value.all { it in '0'..'9' } }?.toIntOrNull()

        private fun base64Url(text: String?, size: Int): ByteArray? = try {
            text?.let { Base64.getUrlDecoder().decode(it) }?.takeIf { it.size == size }
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
