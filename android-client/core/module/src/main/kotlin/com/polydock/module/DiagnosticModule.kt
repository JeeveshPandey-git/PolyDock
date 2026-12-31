package com.polydock.module

import com.google.protobuf.ByteString
import com.polydock.protocol.DatagramHeader
import com.polydock.protocol.StreamType
import com.polydock.protocol.v1.DiagnosticEcho
import com.polydock.protocol.v1.Envelope

/**
 * Internal echo module, not one of the 13 features and without UI. It proves that control
 * messages and datagrams reach a module and can be answered. The first byte of a datagram
 * payload is 0 for a request and 1 for a reply.
 */
class DiagnosticModule(
    private val onReply: (data: ByteArray, datagram: Boolean) -> Unit = { _, _ -> },
) : IFeatureModule {
    override val id = ID
    override val controlMessages = setOf(Envelope.BodyCase.DIAGNOSTIC)
    override val streams = setOf(StreamType.DIAGNOSTIC)

    // Datagram calls never overlap, so one reply buffer is enough.
    private val echo = ByteArray(DatagramHeader.MAX_PAYLOAD_SIZE)

    @Volatile private var current: ModuleSession? = null

    override fun init(context: ModuleContext) = FeatureAvailability.READY

    override fun start(session: ModuleSession) {
        current = session
    }

    override fun stop(session: ModuleSession) {
        if (current === session) current = null
    }

    /** Sends an echo request over the control connection. */
    fun ping(data: ByteArray) {
        current?.send(echoMessage(reply = false, ByteString.copyFrom(data), requestId = 1))
    }

    /** Sends an echo request as a datagram. */
    fun pingDatagram(data: ByteArray) {
        val request = byteArrayOf(REQUEST) + data
        current?.sendDatagram(StreamType.DIAGNOSTIC, 0, 0, request, 0, request.size)
    }

    override fun onControl(session: ModuleSession, message: Envelope) {
        val diagnostic = message.diagnostic
        if (diagnostic.reply) {
            onReply(diagnostic.data.toByteArray(), false)
        } else {
            session.send(echoMessage(reply = true, diagnostic.data, message.requestId))
        }
    }

    override fun onDatagram(session: ModuleSession, header: DatagramHeader, payload: ByteArray) {
        val length = header.payloadLength
        if (length == 0) return
        if (payload[0] != REQUEST) {
            onReply(payload.copyOfRange(1, length), true)
            return
        }
        payload.copyInto(echo, 0, 0, length)
        echo[0] = REPLY
        session.sendDatagram(StreamType.DIAGNOSTIC, header.streamId, 0, echo, 0, length)
    }

    private fun echoMessage(reply: Boolean, data: ByteString, requestId: Int) = Envelope.newBuilder()
        .setRequestId(requestId)
        .setDiagnostic(DiagnosticEcho.newBuilder().setReply(reply).setData(data))
        .build()

    companion object {
        const val ID = "diagnostic"
        private const val REQUEST: Byte = 0
        private const val REPLY: Byte = 1
    }
}
