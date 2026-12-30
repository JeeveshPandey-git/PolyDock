package com.polydock.app.ui

import com.polydock.transport.AuthRejectedException
import com.polydock.transport.CertificateMismatchException
import com.polydock.transport.PairingRefusedException
import com.polydock.transport.VersionMismatchException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UserMessagesTest {
    private fun mismatch(phone: Int, pc: Int) = VersionMismatchException("0.1.0-alpha", phone, "0.2.0-beta", pc)

    @Test
    fun anOlderPhoneIsToldToUpdateThePhone() {
        val message = UserMessages.describe(mismatch(1, 2), usb = false)
        assertEquals("Update PolyDock on this phone", message.title)
        assertTrue(message.body, "0.1.0-alpha (protocol 1)" in message.body)
        assertTrue(message.body, "0.2.0-beta (protocol 2)" in message.body)
    }

    @Test
    fun anOlderPcIsToldToUpdateThePc() {
        assertEquals("Update PolyDock on your PC", UserMessages.describe(mismatch(2, 1), usb = false).title)
    }

    @Test
    fun eachRefusalSaysWhatToDo() {
        fun body(reason: PairingRefusedException.Reason) =
            UserMessages.describe(PairingRefusedException(reason), usb = false).body

        assertTrue("Pairing tab" in body(PairingRefusedException.Reason.CLOSED))
        assertTrue("PIN" in body(PairingRefusedException.Reason.WRONG_CODE))
        assertTrue("minute" in body(PairingRefusedException.Reason.RATE_LIMITED))
    }

    @Test
    fun aRejectedKeyOrChangedCertificateAsksForPairingAgain() {
        assertTrue("pair" in UserMessages.describe(AuthRejectedException(), usb = false).body)
        assertTrue("pair" in UserMessages.describe(CertificateMismatchException(), usb = false).body)
    }

    @Test
    fun unreachableAdviceDependsOnTheTransport() {
        assertTrue("USB debugging" in UserMessages.describe(SocketTimeoutException(), usb = true).body)
        assertTrue("Firewall" in UserMessages.describe(SocketTimeoutException(), usb = false).body)
    }

    @Test
    fun aLocalFaultIsNotBlamedOnTheNetwork() {
        assertEquals("Something went wrong", UserMessages.describe(SecurityException(), usb = false).title)
    }
}
