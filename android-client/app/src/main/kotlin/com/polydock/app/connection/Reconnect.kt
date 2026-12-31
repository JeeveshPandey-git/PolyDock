package com.polydock.app.connection

import com.polydock.app.discovery.DiscoveredPc
import com.polydock.protocol.PolyDockPorts
import com.polydock.transport.AuthRejectedException
import com.polydock.transport.CertificateMismatchException
import com.polydock.transport.HostAddresses
import com.polydock.transport.PairedHost
import com.polydock.transport.PairingRefusedException
import com.polydock.transport.ProtocolViolationException
import com.polydock.transport.VersionMismatchException
import java.io.IOException

/** Exponential backoff with a fixed number of attempts. */
data class ReconnectPolicy(
    val initialMillis: Long = 1_000,
    val maxMillis: Long = 30_000,
    val maxAttempts: Int = 8,
    /** A session that stays up this long earns a fresh set of attempts. */
    val stableMillis: Long = 10_000,
) {
    /** The wait before [attempt], counted from 1. */
    fun delayMillis(attempt: Int): Long = (initialMillis shl (attempt - 1).coerceIn(0, 30)).coerceAtMost(maxMillis)

    companion object {
        /** Never retry. */
        val NONE = ReconnectPolicy(maxAttempts = 0)
    }
}

fun interface Cancellable {
    fun cancel()
}

fun interface Scheduler {
    fun schedule(delayMillis: Long, task: () -> Unit): Cancellable
}

/** What to connect to, and how. */
class Target(val host: PairedHost, val addresses: List<String>, val usb: Boolean)

/**
 * Null when there is no address to try. Over Wi-Fi, what the PC advertises now replaces
 * the stored ports; without an advertised UDP port it is the default one.
 */
fun targetFor(stored: PairedHost, seen: DiscoveredPc?, usb: Boolean): Target? {
    val addresses = HostAddresses.candidates(usb, seen?.addresses.orEmpty(), stored.addresses)
    if (addresses.isEmpty()) return null
    val host = if (!usb && seen != null) {
        stored.copy(port = seen.port, udpPort = seen.udpPort ?: PolyDockPorts.UDP)
    } else {
        stored
    }
    return Target(host, addresses, usb)
}

/** Only a lost or unreachable connection is worth repeating. Refusals need the user. */
internal fun isRetryable(cause: Throwable): Boolean = cause is IOException &&
    cause !is VersionMismatchException &&
    cause !is AuthRejectedException &&
    cause !is CertificateMismatchException &&
    cause !is PairingRefusedException &&
    cause !is ProtocolViolationException
