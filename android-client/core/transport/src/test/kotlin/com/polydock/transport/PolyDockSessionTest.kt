package com.polydock.transport

import com.polydock.protocol.DatagramHeader
import com.polydock.protocol.DatagramKeys
import com.polydock.protocol.DatagramOpener
import com.polydock.protocol.DatagramSealer
import com.polydock.protocol.StreamType
import com.polydock.protocol.TunnelFraming
import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.Pong
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PolyDockSessionTest {
    private val secret = ByteArray(32) { 9 }
    private val keys = DatagramKeys.derive(secret, 7)

    private class Events : SessionListener {
        val roundTrips = LinkedBlockingQueue<Long>()
        val alive = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val closeCount = AtomicInteger()
        override fun onStatus(roundTripMillis: Long?, datagramsAlive: Boolean) {
            roundTripMillis?.let { roundTrips.offer(it) }
            if (datagramsAlive) alive.countDown()
        }

        override fun onClosed(cause: Throwable?) {
            closeCount.incrementAndGet()
            closed.countDown()
        }
    }

    /** Answers pings until the phone goes away, or for [pings] pings. */
    private fun pongs(channel: ControlChannel, pings: Int = Int.MAX_VALUE) {
        repeat(pings) {
            val ping = channel.receive(ControlChannel.MAX_AUTHENTICATED)?.ping ?: return
            channel.send(Envelope.newBuilder().setPong(Pong.newBuilder().setPingSentAtUs(ping.sentAtUs)).build())
        }
    }

    private fun session(pc: ScriptedPc, link: DatagramLink, events: Events) = PolyDockSession(
        control = pc.channel,
        link = link,
        keys = keys,
        sessionId = 7,
        protocolVersion = 1,
        listener = events,
        pingIntervalMillis = 50,
        keepaliveIntervalMillis = 50,
    )

    @Test
    fun pingsMeasureTheRoundTripAndUdpKeepalivesMarkTheDatagramChannelAlive() {
        val pcSocket = DatagramSocket(0, InetAddress.getLoopbackAddress()).apply { soTimeout = 10_000 }
        val events = Events()
        ScriptedPc { pongs(it) }.use { pc ->
            val link = UdpDatagramLink(InetAddress.getLoopbackAddress(), pcSocket.localPort)
            session(pc, link, events).use { session ->
                session.start()

                // The phone speaks first, and what it sends opens with the session keys.
                val packet = DatagramPacket(ByteArray(2048), 2048)
                pcSocket.receive(packet)
                val header = DatagramHeader()
                val plain = ByteArray(DatagramHeader.MAX_DATAGRAM_SIZE)
                val opener = DatagramOpener(keys.clientToServer, 1, 7)
                assertTrue(opener.open(packet.data, packet.length, plain, header))
                assertEquals(StreamType.KEEPALIVE, header.streamType)

                val sealer = DatagramSealer(keys.serverToClient, 1, 7)
                val reply = ByteArray(DatagramHeader.MAX_DATAGRAM_SIZE)
                val length = sealer.seal(StreamType.KEEPALIVE, 0, 0, 1, ByteArray(0), 0, 0, reply)
                pcSocket.send(DatagramPacket(reply, length, packet.socketAddress))

                assertTrue(events.alive.await(10, TimeUnit.SECONDS))
                assertTrue(checkNotNull(events.roundTrips.poll(10, TimeUnit.SECONDS)) >= 0)
            }
        }
        pcSocket.close()
    }

    @Test
    fun overUsbDatagramsTravelThroughTheTunnelStillEncrypted() {
        val received = LinkedBlockingQueue<ByteArray>()
        val events = Events()
        ScriptedPc { pongs(it) }.use { control ->
            ScriptedTunnel { input, _ ->
                val buffer = ByteArray(DatagramHeader.MAX_DATAGRAM_SIZE)
                val opener = DatagramOpener(keys.clientToServer, 1, 7)
                val plain = ByteArray(DatagramHeader.MAX_DATAGRAM_SIZE)
                val header = DatagramHeader()
                while (true) {
                    val length = TunnelFraming.read(input, buffer)
                    if (length < 0) break
                    check(opener.open(buffer, length, plain, header))
                    if (header.streamType == StreamType.POINTER_MOTION) received.offer(plain.copyOf(header.payloadLength))
                }
            }.use { tunnel ->
                session(control, tunnel.link, events).use { session ->
                    session.start()
                    val payload = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)

                    session.sendDatagram(StreamType.POINTER_MOTION, 0, 0, payload, 0, payload.size)

                    assertArrayEquals(payload, received.poll(10, TimeUnit.SECONDS))
                }
            }
        }
    }

    @Test
    fun aClosedControlConnectionEndsTheSessionExactlyOnce() {
        val events = Events()
        ScriptedPc { pongs(it, pings = 2) }.use { pc ->
            val session = session(pc, UdpDatagramLink(InetAddress.getLoopbackAddress(), 9), events)
            session.start()

            assertTrue(events.closed.await(10, TimeUnit.SECONDS))
            session.close()
            session.sendDatagram(StreamType.KEEPALIVE, 0, 0, ByteArray(0), 0, 0)

            assertEquals(1, events.closeCount.get())
        }
    }
}
