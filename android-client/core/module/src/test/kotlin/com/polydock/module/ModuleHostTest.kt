package com.polydock.module

import com.polydock.protocol.DatagramHeader
import com.polydock.protocol.StreamType
import com.polydock.protocol.v1.DiagnosticEcho
import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.FeatureState
import com.polydock.protocol.v1.FeatureStatus
import com.polydock.protocol.v1.StreamControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleHostTest {
    private class FakeSession : ModuleSession {
        val sent = ArrayList<Envelope>()
        override val sessionId = 1L
        override var isOpen = true

        override fun send(message: Envelope) {
            sent.add(message)
        }

        override fun sendDatagram(
            streamType: StreamType,
            streamId: Int,
            flags: Int,
            payload: ByteArray,
            offset: Int,
            length: Int,
        ) = Unit
    }

    private class FakeModule(
        override val id: String,
        private val message: Envelope.BodyCase?,
        private val stream: StreamType,
        private val failOn: String? = null,
        private val probe: FeatureAvailability = FeatureAvailability.READY,
    ) : IFeatureModule {
        val calls = ArrayList<String>()
        override val controlMessages get() = listOfNotNull(message).toSet()
        override val streams get() = setOf(stream)

        override fun init(context: ModuleContext) = probe.also { record("init") }
        override fun start(session: ModuleSession) = record("start")
        override fun stop(session: ModuleSession) = record("stop")
        override fun onControl(session: ModuleSession, message: Envelope) = record("control")
        override fun onDatagram(session: ModuleSession, header: DatagramHeader, payload: ByteArray) =
            record("datagram")

        override fun onPeerStatus(session: ModuleSession, status: FeatureAvailability) = record("peer")
        override fun dispose() = record("dispose")

        private fun record(call: String) {
            calls.add(call)
            check(call != failOn) { "Test failure." }
        }
    }

    private fun diagnostic(failOn: String? = null) =
        FakeModule("fake", Envelope.BodyCase.DIAGNOSTIC, StreamType.DIAGNOSTIC, failOn)

    private fun pointer() = FakeModule("pointer", null, StreamType.POINTER_MOTION)

    private fun header(type: StreamType) = DatagramHeader().apply {
        streamType = type
        payloadLength = 1
    }

    private val echo = Envelope.newBuilder().setRequestId(1).setDiagnostic(DiagnosticEcho.getDefaultInstance()).build()

    private fun ModuleHost.datagram(session: ModuleSession, type: StreamType) =
        dispatchDatagram(session, header(type), byteArrayOf(0))

    @Test
    fun routesByMessageAndStreamAndRunsTheLifecycleInOrder() {
        val host = ModuleHost()
        val fake = diagnostic()
        val pointer = pointer()
        host.register(fake)
        host.register(pointer)
        val session = FakeSession()

        host.openSession(session)
        assertTrue(host.dispatchControl(session, echo))
        assertTrue(host.datagram(session, StreamType.POINTER_MOTION))
        val stream = StreamControl.newBuilder().setStreamType(StreamType.POINTER_MOTION.id)
        assertTrue(host.dispatchControl(session, Envelope.newBuilder().setStream(stream).build()))
        host.closeSession(session)
        host.closeSession(session)
        host.close()

        assertEquals(listOf("init", "start", "control", "stop", "dispose"), fake.calls)
        assertEquals(listOf("init", "start", "datagram", "control", "stop", "dispose"), pointer.calls)
    }

    @Test
    fun tellsThePcWhatIsAvailableAndRecordsWhatThePcSays() {
        val host = ModuleHost()
        val fake = diagnostic()
        host.register(fake)
        host.register(
            FakeModule(
                "microphone", null, StreamType.MIC_AUDIO,
                probe = FeatureAvailability.unavailable("No permission.", "mic"),
            ),
        )
        val session = FakeSession()

        host.openSession(session)
        val status = FeatureStatus.newBuilder().setFeatureId("fake").setState(FeatureState.FEATURE_STATE_DEGRADED)
        host.dispatchControl(session, Envelope.newBuilder().setFeatureStatus(status).build())

        assertEquals(listOf("fake", "microphone"), session.sent.map { it.featureStatus.featureId })
        assertEquals(FeatureState.FEATURE_STATE_UNAVAILABLE, session.sent[1].featureStatus.state)
        assertEquals("mic", session.sent[1].featureStatus.setupGuideId)
        assertEquals(FeatureState.FEATURE_STATE_DEGRADED, host.peerAvailability(session, "fake")?.state)
        assertTrue("peer" in fake.calls)
        assertFalse(host.datagram(session, StreamType.MIC_AUDIO))
    }

    @Test
    fun aFailingModuleIsDisabledAlone() {
        for (failOn in listOf("init", "start", "control", "datagram")) {
            val host = ModuleHost()
            host.register(diagnostic(failOn))
            host.register(pointer())
            val session = FakeSession()

            host.openSession(session)
            host.dispatchControl(session, echo)
            host.datagram(session, StreamType.DIAGNOSTIC)

            assertEquals(failOn, FeatureState.FEATURE_STATE_UNAVAILABLE, host.availability("fake")?.state)
            assertFalse(failOn, host.dispatchControl(session, echo))
            assertTrue(failOn, host.datagram(session, StreamType.POINTER_MOTION))
        }
    }

    @Test
    fun nothingStartsForASessionThatHasAlreadyEnded() {
        val host = ModuleHost()
        val fake = diagnostic()
        host.register(fake)
        val session = FakeSession().apply { isOpen = false }

        host.openSession(session)

        assertEquals(listOf("init"), fake.calls)
        assertFalse(host.datagram(session, StreamType.DIAGNOSTIC))
        assertTrue(session.sent.isEmpty())
    }

    @Test
    fun twoModulesCannotClaimTheSameRoute() {
        val host = ModuleHost()
        host.register(diagnostic())

        assertThrows(IllegalArgumentException::class.java) { host.register(diagnostic()) }
        assertThrows(IllegalArgumentException::class.java) {
            host.register(FakeModule("other", Envelope.BodyCase.DIAGNOSTIC, StreamType.STYLUS))
        }
        assertThrows(IllegalArgumentException::class.java) {
            host.register(FakeModule("other", null, StreamType.DIAGNOSTIC))
        }
        assertThrows(IllegalArgumentException::class.java) {
            host.register(FakeModule("other", Envelope.BodyCase.PING, StreamType.STYLUS))
        }
    }
}
