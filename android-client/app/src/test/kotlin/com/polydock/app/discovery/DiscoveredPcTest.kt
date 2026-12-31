package com.polydock.app.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiscoveredPcTest {
    private val id = "0123456789abcdef0123456789abcdef"

    private fun txt(vararg pairs: Pair<String, String?>) = pairs.associate { it.first to it.second?.toByteArray() }

    private fun from(
        attributes: Map<String, ByteArray?> = txt("id" to id, "pv" to "1", "ver" to "0.1.0-alpha"),
        addresses: List<String> = listOf("192.168.1.5"),
        port: Int = 47810,
    ) = DiscoveredPc.from("DESKTOP", attributes, addresses, port)

    @Test
    fun readsTheTxtRecord() {
        val pc = from()!!
        assertEquals(id, pc.serverId)
        assertEquals("DESKTOP", pc.name)
        assertEquals(1, pc.protocolVersion)
        assertEquals("0.1.0-alpha", pc.versionName)
        assertEquals(47810, pc.port)
    }

    @Test
    fun keepsOnlyLocalAddressesWithIpv4First() {
        val pc = from(addresses = listOf("fe80::1%wlan0", "8.8.8.8", "10.0.0.2"))!!
        assertEquals(listOf("10.0.0.2", "fe80::1%wlan0"), pc.addresses)
    }

    @Test
    fun ignoresRecordsThatCannotBeUsed() {
        assertNull(from(attributes = txt("pv" to "1")))
        assertNull(from(attributes = txt("id" to "not an id!")))
        assertNull(from(addresses = listOf("8.8.8.8")))
        assertNull(from(port = 0))
    }

    @Test
    fun readsTheUdpPortAndIgnoresAnUnusableOne() {
        fun udp(value: String) = from(attributes = txt("id" to id, "udp" to value))!!.udpPort

        assertEquals(50000, udp("50000"))
        assertNull(udp("0"))
        assertNull(udp("70000"))
        assertNull(udp("x"))
        assertNull(from()!!.udpPort)
    }

    @Test
    fun dropsCharactersThatCouldDisguiseTheName() {
        val pc = DiscoveredPc.from(
            "DESK\u202ETOP\u200B\n", txt("id" to id, "ver" to "1\u2066.0"), listOf("192.168.1.5"), 47810,
        )!!

        assertEquals("DESKTOP", pc.name)
        assertEquals("1.0", pc.versionName)
    }

    @Test
    fun anUnreadableProtocolVersionIsUnknown() {
        assertNull(from(attributes = txt("id" to id, "pv" to "x"))!!.protocolVersion)
    }
}
