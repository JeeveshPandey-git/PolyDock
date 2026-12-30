package com.polydock.transport

import com.polydock.protocol.v1.ErrorCode
import java.io.IOException

/** What this phone says about itself in every Hello. */
data class PhoneInfo(
    val deviceId: String,
    val deviceName: String,
    val versionName: String,
    val codename: String,
    val protocolVersion: Int,
)

/** A failure the user can be told something specific about. */
open class PolyDockException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** PROTOCOL.md section 4: no mixed-version operation is attempted. */
class VersionMismatchException(
    val phoneVersionName: String,
    val phoneProtocol: Int,
    val pcVersionName: String,
    val pcProtocol: Int,
) : PolyDockException("Protocol $phoneProtocol on this phone, $pcProtocol on the PC.") {
    /** True when the phone is the older side. */
    val updatePhone: Boolean get() = phoneProtocol < pcProtocol
}

class PairingRefusedException(val reason: Reason) : PolyDockException("Pairing refused: $reason") {
    enum class Reason { CLOSED, WRONG_CODE, RATE_LIMITED, OTHER }
}

class AuthRejectedException : PolyDockException("The PC did not accept this phone's pairing key.")

class CertificateMismatchException : PolyDockException("The PC's certificate is not the paired one.")

class ProtocolViolationException(message: String, cause: Throwable? = null) : PolyDockException(message, cause)

/** Text from the network is cut down before it is shown or stored. */
internal fun cleanLabel(text: String, fallback: String): String =
    text.filter { !it.isISOControl() && it.category != CharCategory.FORMAT }
        .take(64).trim().ifEmpty { fallback }

internal fun refusal(code: ErrorCode): PolyDockException = PairingRefusedException(
    when (code) {
        ErrorCode.ERROR_CODE_PAIRING_CLOSED -> PairingRefusedException.Reason.CLOSED
        ErrorCode.ERROR_CODE_PAIRING_FAILED -> PairingRefusedException.Reason.WRONG_CODE
        ErrorCode.ERROR_CODE_RATE_LIMITED -> PairingRefusedException.Reason.RATE_LIMITED
        else -> PairingRefusedException.Reason.OTHER
    },
)
