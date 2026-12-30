package com.polydock.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostAddressesTest {
    @Test
    fun usbOnlyEverUsesLoopback() {
        val candidates = HostAddresses.candidates(usb = true, listOf("192.168.1.2"), listOf("10.0.0.2"))

        assertEquals(listOf("127.0.0.1"), candidates)
    }

    @Test
    fun wifiTriesWhatDiscoveryFoundBeforeWhatWasStored() {
        val candidates = HostAddresses.candidates(
            usb = false,
            discovered = listOf("192.168.1.9"),
            stored = listOf("192.168.1.2", "192.168.1.9", "127.0.0.1"),
        )

        assertEquals(listOf("192.168.1.9", "192.168.1.2"), candidates)
    }

    @Test
    fun onlyLocalNetworkAddressesAreAccepted() {
        val local = listOf(
            "127.0.0.1", "10.1.2.3", "172.16.0.1", "172.31.255.1", "192.168.0.10",
            "169.254.1.1", "100.64.0.1", "fe80::1%wlan0", "fd00::2", "::1",
        )
        val public = listOf("8.8.8.8", "172.32.0.1", "100.128.0.1", "2001:db8::1", "example.com", "")

        for (address in local) assertTrue(address, HostAddresses.isLocal(address))
        for (address in public) assertFalse(address, HostAddresses.isLocal(address))
    }
}
