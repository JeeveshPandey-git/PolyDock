package com.polydock.transport

import com.polydock.module.BulkConnection
import com.polydock.module.ModuleHost
import com.polydock.protocol.DatagramKeys
import com.polydock.protocol.PairingUri
import com.polydock.protocol.PolyDockPorts
import com.polydock.protocol.v1.ConnectionRole
import java.io.IOException
import java.net.InetAddress

/** An authenticated session. Call [PolyDockSession.start] to run it. */
class ConnectedSession(
    val session: PolyDockSession,
    val address: String,
    val pcVersionName: String,
    val pcCodename: String,
)

/**
 * Pairs with and connects to a PC. The phone initiates every connection. All calls
 * block and do network I/O.
 */
class PolyDockClient(private val phone: PhoneInfo, private val modules: ModuleHost? = null) {

    /** A QR code carries no UDP port, so [udpPort] comes from discovery when it is known. */
    fun pairWithQr(
        uri: PairingUri,
        addresses: List<String>,
        name: String,
        udpPort: Int = PolyDockPorts.UDP,
    ): PairedHost {
        if (uri.protocolVersion != phone.protocolVersion) {
            throw VersionMismatchException(phone.versionName, phone.protocolVersion, UNKNOWN_VERSION, uri.protocolVersion)
        }
        val (connection, address) = firstReachable(addresses, uri.port, uri.fingerprint, PAIRING_TIMEOUT)
        val result = connection.use {
            PairingHandshake.withQr(it.channel, phone, uri.secret, uri.serverId, it.fingerprint)
        }
        return paired(result, name, uri.fingerprint, listOf(address) + uri.addresses, uri.port, udpPort)
    }

    fun pairWithPin(
        addresses: List<String>,
        port: Int,
        pin: String,
        name: String,
        udpPort: Int = PolyDockPorts.UDP,
    ): PairedHost {
        val (connection, address) = firstReachable(addresses, port, null, PAIRING_TIMEOUT)
        return connection.use {
            val result = PairingHandshake.withPin(it.channel, phone, pin, it.fingerprint)
            paired(result, name, it.fingerprint, listOf(address), port, udpPort)
        }
    }

    /** [usb] chooses the datagram path: the TCP tunnel instead of UDP. */
    fun connect(host: PairedHost, addresses: List<String>, usb: Boolean, listener: SessionListener): ConnectedSession {
        val (control, address) = firstReachable(addresses, host.port, host.fingerprint, HANDSHAKE_TIMEOUT)
        try {
            val auth = SessionHandshake.authenticate(
                control.channel, phone, ConnectionRole.CONNECTION_ROLE_CONTROL, host.pairingKey, control.fingerprint,
            )
            val secret = checkNotNull(auth.udpSecret)
            val keys = DatagramKeys.derive(secret, auth.sessionId)
            secret.fill(0)
            val link = if (usb) {
                openTunnel(host, address, auth.sessionId)
            } else {
                UdpDatagramLink(InetAddress.getByName(address), host.udpPort)
            }
            // Pongs arrive every two seconds, so longer silence means the PC is gone.
            control.socket.soTimeout = SILENCE_TIMEOUT
            val session = PolyDockSession(
                control.channel, link, keys, auth.sessionId, phone.protocolVersion, listener,
                modules = modules,
                bulk = {
                    val connection = openBulk(host, address, auth.sessionId)
                    // A stalled download must not wait for ever.
                    connection.socket.soTimeout = BULK_TIMEOUT
                    BulkConnection(connection.socket.inputStream, connection.socket.outputStream, connection)
                },
            )
            return ConnectedSession(session, address, auth.pcVersionName, auth.pcCodename)
        } catch (failure: Throwable) {
            control.close()
            throw failure
        }
    }

    /** A BULK connection attached to a live session, for files and images. */
    fun openBulk(host: PairedHost, address: String, sessionId: Long): TlsConnection =
        attach(host, address, sessionId, ConnectionRole.CONNECTION_ROLE_BULK)

    private fun openTunnel(host: PairedHost, address: String, sessionId: Long): DatagramLink {
        val connection = attach(host, address, sessionId, ConnectionRole.CONNECTION_ROLE_TUNNEL_REALTIME)
        connection.socket.soTimeout = 0 // It lives and dies with the control connection.
        return TunnelDatagramLink(connection.socket.inputStream, connection.socket.outputStream, connection)
    }

    private fun attach(host: PairedHost, address: String, sessionId: Long, role: ConnectionRole): TlsConnection {
        val connection = Tls.connect(address, host.port, host.fingerprint)
        try {
            SessionHandshake.authenticate(
                connection.channel, phone, role, host.pairingKey, connection.fingerprint, sessionId,
            )
            return connection
        } catch (failure: Throwable) {
            connection.close()
            throw failure
        }
    }

    private fun firstReachable(
        addresses: List<String>,
        port: Int,
        fingerprint: ByteArray?,
        readTimeoutMillis: Int,
    ): Pair<TlsConnection, String> {
        var failure: IOException? = null
        for (address in addresses) {
            try {
                return Tls.connect(address, port, fingerprint, readTimeoutMillis = readTimeoutMillis) to address
            } catch (error: IOException) {
                // A certificate mismatch says more than a timeout on another address.
                if (failure !is CertificateMismatchException) failure = error
            }
        }
        throw failure ?: PolyDockException("No address is known for this PC.")
    }

    private fun paired(
        result: PairingResult,
        name: String,
        fingerprint: ByteArray,
        addresses: List<String>,
        port: Int,
        udpPort: Int,
    ) = PairedHost(
        result.serverId,
        cleanLabel(name, "PolyDock PC"),
        fingerprint,
        result.pairingKey,
        HostAddresses.candidates(usb = false, discovered = addresses, stored = emptyList()),
        port,
        udpPort,
    )

    private companion object {
        const val HANDSHAKE_TIMEOUT = 10_000
        const val PAIRING_TIMEOUT = 30_000
        const val SILENCE_TIMEOUT = 6_000
        const val BULK_TIMEOUT = 30_000
    }
}
