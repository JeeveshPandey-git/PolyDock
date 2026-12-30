package com.polydock.transport

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

class TlsConnection(
    val socket: SSLSocket,
    /** SHA-256 of the DER certificate the PC showed. */
    val fingerprint: ByteArray,
) : Closeable {
    val channel = ControlChannel(socket.inputStream, socket.outputStream, this)

    override fun close() = socket.close()
}

/**
 * TLS 1.2 or later to a PC with a self-signed certificate. Trust is the pinned
 * fingerprint, not a certificate authority or a host name (PROTOCOL.md section 3).
 */
object Tls {
    /**
     * [pinnedFingerprint] is null only for PIN pairing, where J-PAKE confirmation
     * checks the certificate afterwards.
     */
    fun connect(
        host: String,
        port: Int,
        pinnedFingerprint: ByteArray?,
        connectTimeoutMillis: Int = 3_000,
        readTimeoutMillis: Int = 10_000,
    ): TlsConnection {
        val trust = PinningTrustManager(pinnedFingerprint)
        // A context per connection: a resumed session would skip the certificate check.
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        val plain = Socket()
        try {
            plain.tcpNoDelay = true
            plain.connect(InetSocketAddress(InetAddress.getByName(host), port), connectTimeoutMillis)
            plain.soTimeout = readTimeoutMillis
            val socket = context.socketFactory.createSocket(plain, host, port, true) as SSLSocket
            socket.enabledProtocols =
                socket.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
            socket.startHandshake()
            return TlsConnection(socket, checkNotNull(trust.seen) { "No certificate was checked." })
        } catch (failure: IOException) {
            plain.close()
            if (trust.rejected) throw CertificateMismatchException()
            throw failure
        }
    }

    private class PinningTrustManager(private val pinned: ByteArray?) : X509TrustManager {
        var seen: ByteArray? = null
        var rejected = false

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("No certificate.")
            val digest = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
            if (pinned != null && !MessageDigest.isEqual(pinned, digest)) {
                rejected = true
                throw CertificateException("Certificate does not match the pinned fingerprint.")
            }
            seen = digest
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            throw CertificateException("This side never checks clients.")

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
