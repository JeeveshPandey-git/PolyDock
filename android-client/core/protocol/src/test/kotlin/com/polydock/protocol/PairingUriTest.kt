package com.polydock.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PairingUriTest {
    private val good = Vectors.auth.text("qrText")

    @Test
    fun anEmptyAddressListIsAllowed() {
        val uri = PairingUri.parse(good.replace("h=192.168.1.20,10.0.0.5", "h="))

        assertEquals(emptyList<String>(), uri?.addresses)
    }

    @Test
    fun brokenOrHostileTextIsRejected() {
        val bad = listOf(
            "",
            "https://pair?v=1",
            good.replace("polydock://", "polydock:"),
            good.replace("p=47810", "p=0"),
            good.replace("p=47810", "p=65536"),
            good.replace("p=47810", "p=+80"),
            good.replace("v=1", "v=-1"),
            good.replace("id=00112233445566778899aabbccddeeff", "id="),
            good.replace("&s=", "&s=!!"),
            good.replace("h=192.168.1.20,10.0.0.5", "h=evil.example.com"),
            good.replace("h=192.168.1.20,10.0.0.5", "h=999.1.1.1"),
            good + "&v=1",
            good.substringBefore("&s="),
        )

        for (text in bad) assertNull(text, PairingUri.parse(text))
    }
}
