package com.polydock.app.ui

import com.polydock.transport.AuthRejectedException
import com.polydock.transport.CertificateMismatchException
import com.polydock.transport.PairingRefusedException
import com.polydock.transport.ProtocolViolationException
import com.polydock.transport.VersionMismatchException
import java.io.IOException

data class UserMessage(val title: String, val body: String)

/** What the user is told when something fails: what happened and what to do. */
object UserMessages {
    fun describe(error: Throwable, usb: Boolean): UserMessage = when (error) {
        is VersionMismatchException -> versionMismatch(error)
        is PairingRefusedException -> refusal(error.reason)
        is AuthRejectedException -> UserMessage(
            "Pair this PC again",
            "The PC no longer accepts this phone. Forget the PC here, then pair again.",
        )
        is CertificateMismatchException -> UserMessage(
            "This PC's identity has changed",
            "It does not match the PC you paired with, so nothing was sent. If you reinstalled " +
                "PolyDock on the PC, forget it here and pair again.",
        )
        is ProtocolViolationException -> UserMessage(
            "Unexpected reply from the PC",
            "The connection was dropped to be safe. Restart PolyDock on both devices and try again.",
        )
        !is IOException -> UserMessage("Something went wrong", "${error.javaClass.simpleName}. Please try again.")
        else -> if (usb) {
            UserMessage(
                "Couldn't reach the PC over USB",
                "Check that the cable is connected, USB debugging is allowed on this phone, " +
                    "PolyDock is running and USB mode is turned on in it.",
            )
        } else {
            UserMessage(
                "Couldn't reach the PC",
                "Check that both are on the same Wi-Fi, PolyDock is running on the PC and " +
                    "Windows Firewall allows it on private networks.",
            )
        }
    }

    private fun versionMismatch(error: VersionMismatchException) = UserMessage(
        if (error.updatePhone) "Update PolyDock on this phone" else "Update PolyDock on your PC",
        "This phone has ${error.phoneVersionName} (protocol ${error.phoneProtocol}). " +
            "The PC has ${error.pcVersionName} (protocol ${error.pcProtocol}). " +
            "They can connect once both use the same protocol.",
    )

    private fun refusal(reason: PairingRefusedException.Reason) = when (reason) {
        PairingRefusedException.Reason.CLOSED -> UserMessage(
            "Pairing isn't open on the PC",
            "Open the Pairing tab in PolyDock on the PC and start pairing, then try again.",
        )
        PairingRefusedException.Reason.WRONG_CODE -> UserMessage(
            "Wrong or expired code",
            "Check the PIN on the PC. After three wrong tries, start pairing again on the PC.",
        )
        PairingRefusedException.Reason.RATE_LIMITED -> UserMessage(
            "Too many attempts",
            "Wait a minute before trying again.",
        )
        PairingRefusedException.Reason.OTHER -> UserMessage(
            "Pairing failed",
            "The PC refused the request. Start pairing again on the PC.",
        )
    }
}
