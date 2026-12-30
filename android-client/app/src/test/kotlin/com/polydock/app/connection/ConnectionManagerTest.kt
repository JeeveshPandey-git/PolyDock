package com.polydock.app.connection

import com.polydock.transport.PairedHost
import com.polydock.transport.SessionListener
import java.io.IOException
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionManagerTest {
    /** Runs background work only when the test says so. */
    private class Queue : Executor {
        private val tasks = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) {
            tasks.addLast(command)
        }

        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeFirst().run()
        }
    }

    private class FakeSession(val listener: SessionListener) : LiveSession {
        var started = false
        var closed = false
        override fun start() {
            started = true
        }

        override fun close() {
            closed = true
            listener.onClosed(null)
        }
    }

    private val queue = Queue()
    private val sessions = mutableListOf<FakeSession>()
    private var failure: IOException? = null
    private val connectedTo = mutableListOf<String>()
    private val manager = ConnectionManager(
        connector = { _, _, _, listener ->
            failure?.let { throw it }
            val session = FakeSession(listener).also(sessions::add)
            Connection(session, "192.168.1.5", "0.1.0-alpha", "Anchor")
        },
        executor = queue,
        onConnected = { host, address -> connectedTo.add("${host.name}@$address") },
    )

    private val host = PairedHost("a".repeat(32), "DESKTOP", ByteArray(32), ByteArray(32), emptyList(), 47810)

    private fun connect() = manager.connect(host, listOf("192.168.1.5"), usb = false)

    @Test
    fun connectingThenConnectedWithAStartedSession() {
        connect()
        assertEquals("DESKTOP", (manager.state.value as ConnectionState.Connecting).pcName)

        queue.runAll()

        val state = manager.state.value as ConnectionState.Connected
        assertEquals("192.168.1.5", state.address)
        assertEquals("0.1.0-alpha", state.pcVersionName)
        assertTrue(sessions.single().started)
        assertEquals(listOf("DESKTOP@192.168.1.5"), connectedTo)
    }

    @Test
    fun statusUpdatesThePingAndDataChannel() {
        connect()
        queue.runAll()
        sessions.single().listener.onStatus(7, true)

        val state = manager.state.value as ConnectionState.Connected
        assertEquals(7L, state.roundTripMillis)
        assertTrue(state.datagramsAlive)
    }

    @Test
    fun aLostSessionIsReportedAsAFailure() {
        connect()
        queue.runAll()
        val cause = IOException("gone")
        sessions.single().listener.onClosed(cause)

        assertSame(cause, (manager.state.value as ConnectionState.Failed).error)
    }

    @Test
    fun aFailedConnectIsReported() {
        failure = IOException("unreachable")
        connect()
        queue.runAll()

        assertSame(failure, (manager.state.value as ConnectionState.Failed).error)
    }

    @Test
    fun disconnectClosesTheSession() {
        connect()
        queue.runAll()
        manager.disconnect()
        queue.runAll()

        assertEquals(ConnectionState.Idle, manager.state.value)
        assertTrue(sessions.single().closed)
    }

    @Test
    fun aSessionThatArrivesAfterDisconnectIsClosedUnused() {
        connect()
        manager.disconnect()
        queue.runAll()

        assertEquals(ConnectionState.Idle, manager.state.value)
        assertTrue(sessions.all { it.closed && !it.started })
        assertTrue(connectedTo.isEmpty())
    }

    @Test
    fun anOldSessionCannotChangeTheStateOfANewOne() {
        connect()
        queue.runAll()
        connect()
        queue.runAll()
        sessions.first().listener.onClosed(IOException("late"))
        sessions.first().listener.onStatus(99, false)

        assertTrue(sessions.first().closed)
        assertNull((manager.state.value as ConnectionState.Connected).roundTripMillis)
    }
}
