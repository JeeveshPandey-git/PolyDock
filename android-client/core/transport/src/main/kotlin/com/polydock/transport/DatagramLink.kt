package com.polydock.transport

import com.polydock.protocol.TunnelFraming
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PortUnreachableException

/**
 * Where sealed datagrams go: UDP on Wi-Fi, a TCP tunnel over USB. Send from one thread
 * at a time and receive from one thread.
 */
interface DatagramLink : Closeable {
    fun send(datagram: ByteArray, length: Int)

    /**
     * Blocks for the next datagram and returns its length; 0 if there was nothing to
     * deliver, -1 once the link is gone. [buffer] holds at least a maximum-size datagram.
     */
    fun receive(buffer: ByteArray): Int
}

class UdpDatagramLink(address: InetAddress, port: Int) : DatagramLink {
    private val socket = DatagramSocket().apply { connect(InetSocketAddress(address, port)) }

    // Reused for every datagram: nothing is allocated per packet.
    private val outgoing = DatagramPacket(ByteArray(0), 0)
    private val incoming = DatagramPacket(ByteArray(0), 0)

    override fun send(datagram: ByteArray, length: Int) {
        outgoing.setData(datagram, 0, length)
        socket.send(outgoing)
    }

    override fun receive(buffer: ByteArray): Int = try {
        incoming.setData(buffer)
        socket.receive(incoming)
        incoming.length
    } catch (_: PortUnreachableException) {
        0 // The PC is not listening yet, or is restarting.
    } catch (failure: IOException) {
        if (!socket.isClosed) throw failure
        -1
    }

    override fun close() = socket.close()
}

/** PROTOCOL.md section 7. The connection is already authenticated. */
class TunnelDatagramLink(
    private val input: InputStream,
    private val output: OutputStream,
    private val resource: Closeable,
) : DatagramLink {
    private val scratch = ByteArray(TunnelFraming.SCRATCH_SIZE)

    override fun send(datagram: ByteArray, length: Int) {
        TunnelFraming.write(output, datagram, length, scratch)
        output.flush()
    }

    override fun receive(buffer: ByteArray): Int = TunnelFraming.read(input, buffer)

    override fun close() = resource.close()
}
