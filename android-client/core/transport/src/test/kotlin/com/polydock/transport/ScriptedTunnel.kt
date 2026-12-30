package com.polydock.transport

import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** A USB tunnel link connected over loopback to a scripted PC, without TLS. */
class ScriptedTunnel(script: (InputStream, OutputStream) -> Unit) : AutoCloseable {
    private val listener = ServerSocket(0, 1, InetAddress.getLoopbackAddress())

    init {
        thread(isDaemon = true) {
            runCatching { listener.accept().use { script(it.getInputStream(), it.getOutputStream()) } }
        }
    }

    private val socket = Socket(InetAddress.getLoopbackAddress(), listener.localPort)

    val link: DatagramLink = TunnelDatagramLink(socket.getInputStream(), socket.getOutputStream(), socket)

    override fun close() {
        socket.close()
        listener.close()
    }
}
