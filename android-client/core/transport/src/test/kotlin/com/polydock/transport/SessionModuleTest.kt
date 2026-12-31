package com.polydock.transport

import com.google.protobuf.ByteString
import com.polydock.module.DiagnosticModule
import com.polydock.module.ModuleHost
import com.polydock.protocol.DatagramHeader
import com.polydock.protocol.DatagramKeys
import com.polydock.protocol.DatagramOpener
import com.polydock.protocol.DatagramSealer
import com.polydock.protocol.StreamType
import com.polydock.protocol.TunnelFraming
import com.polydock.protocol.v1.DiagnosticEcho
import com.polydock.protocol.v1.Envelope
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** A whole phone session with a module: control and datagrams, in and out. */
class SessionModuleTest {
    private val keys = DatagramKeys.derive(ByteArray(32) { 9 }, 7)

    private object Quiet : SessionListener {
        override fun onStatus(roundTripMillis: Long?, datagramsAlive: Boolean) = Unit
        override fun onClosed(cause: Throwable?) = Unit
    }

    @Test
    fun theDiagnosticModuleAnswersTheControlAndDatagramEchoes() {
        val controlReply = LinkedBlockingQueue<Envelope>()
        val datagramReply = LinkedBlockingQueue<ByteArray>()
        val finished = CountDownLatch(1)
        val modules = ModuleHost().apply { register(DiagnosticModule()) }
        val request = Envelope.newBuilder()
            .setRequestId(5)
            .setDiagnostic(DiagnosticEcho.newBuilder().setData(ByteString.copyFrom(byteArrayOf(4, 2))))
            .build()

        ScriptedPc { channel ->
            channel.send(request)
            while (true) {
                val message = channel.receive(ControlChannel.MAX_AUTHENTICATED) ?: break
                if (message.hasDiagnostic()) controlReply.offer(message)
            }
        }.use { pc ->
            ScriptedTunnel { input, output ->
                val sealer = DatagramSealer(keys.serverToClient, 1, 7)
                val opener = DatagramOpener(keys.clientToServer, 1, 7)
                val buffer = ByteArray(DatagramHeader.MAX_DATAGRAM_SIZE)
                val plain = ByteArray(DatagramHeader.MAX_DATAGRAM_SIZE)
                val header = DatagramHeader()

                val sealed = ByteArray(DatagramHeader.MAX_DATAGRAM_SIZE)
                val size = sealer.seal(StreamType.DIAGNOSTIC, 3, 0, 1, byteArrayOf(0, 8, 9), 0, 3, sealed)
                TunnelFraming.write(output, sealed, size, ByteArray(TunnelFraming.SCRATCH_SIZE))
                output.flush()

                while (true) {
                    val length = TunnelFraming.read(input, buffer)
                    if (length < 0) break
                    check(opener.open(buffer, length, plain, header))
                    if (header.streamType == StreamType.DIAGNOSTIC) {
                        datagramReply.offer(plain.copyOf(header.payloadLength))
                    }
                }
                finished.countDown()
            }.use { tunnel ->
                val session = PolyDockSession(pc.channel, tunnel.link, keys, 7, 1, Quiet, modules = modules)
                session.use {
                    it.start()

                    val reply = checkNotNull(controlReply.poll(10, TimeUnit.SECONDS))
                    assertEquals(5, reply.requestId)
                    assertEquals(true, reply.diagnostic.reply)
                    assertArrayEquals(byteArrayOf(4, 2), reply.diagnostic.data.toByteArray())
                    assertArrayEquals(byteArrayOf(1, 8, 9), datagramReply.poll(10, TimeUnit.SECONDS))
                }
                finished.await(10, TimeUnit.SECONDS)
            }
        }
    }
}
