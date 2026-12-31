package com.polydock.app.connection

import com.polydock.app.discovery.DiscoveredPc
import com.polydock.transport.AuthRejectedException
import com.polydock.transport.PairedHost
import com.polydock.transport.SessionListener
import java.io.IOException
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectTest {
    private class Queue : Executor {
        private val tasks = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) {
            tasks.addLast(command)
        }

        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeFirst().run()
        }
    }

    private class Timer(val delayMillis: Long, val task: () -> Unit) {
        var cancelled = false
    }

    private class FakeSession(val listener: SessionListener) : LiveSession {
        override fun start() = Unit
        override fun close() = listener.onClosed(null)
    }

    private val queue = Queue()
    private val timers = mutableListOf<Timer>()
    private val sessions = mutableListOf<FakeSession>()
    private val usbAttempts = mutableListOf<Boolean>()
    private var failure: Exception? = null
    private var now = 0L
    private var usbSelected = false
    private var forgotten = false

    private val manager = ConnectionManager(
        connector = { _, _, usb, listener ->
            usbAttempts.add(usb)
            failure?.let { throw it }
            Connection(FakeSession(listener).also(sessions::add), "192.168.1.5", "0.1.0-alpha", "Anchor")
        },
        executor = queue,
        policy = ReconnectPolicy(initialMillis = 100, maxMillis = 400, maxAttempts = 4, stableMillis = 1_000),
        scheduler = { delay, task ->
            val timer = Timer(delay, task).also(timers::add)
            Cancellable { timer.cancelled = true }
        },
        clockMillis = { now },
        resolve = { last -> if (forgotten) null else Target(last.host, last.addresses, usbSelected) },
    )

    private val host = PairedHost("a".repeat(32), "DESKTOP", ByteArray(32), ByteArray(32), emptyList(), 47810)

    private fun connectAndRun() {
        manager.connect(host, listOf("192.168.1.5"), usb = false)
        queue.runAll()
    }

    private fun drop(cause: Throwable = IOException("gone")) {
        sessions.last().listener.onClosed(cause)
        queue.runAll()
    }

    private fun fire() {
        timers.last().task()
        queue.runAll()
    }

    private val reconnecting get() = manager.state.value as ConnectionState.Reconnecting

    @Test
    fun aDroppedSessionIsRestored() {
        connectAndRun()
        drop()

        assertEquals(1, reconnecting.attempt)
        assertEquals(100L, reconnecting.delayMillis)

        fire()

        assertTrue(manager.state.value is ConnectionState.Connected)
        assertEquals(2, sessions.size)
    }

    @Test
    fun theWaitDoublesUpToTheLimitAndThenItGivesUp() {
        connectAndRun()
        failure = IOException("unreachable")
        drop()
        repeat(4) { fire() }

        assertEquals(listOf(100L, 200L, 400L, 400L), timers.map { it.delayMillis })
        assertTrue(manager.state.value is ConnectionState.Failed)
    }

    @Test
    fun aSessionThatDropsAtOnceDoesNotStartTheCountAgain() {
        connectAndRun()
        drop()
        fire()
        now += 10
        drop()

        assertEquals(2, reconnecting.attempt)
    }

    @Test
    fun aStableSessionStartsTheCountAgain() {
        connectAndRun()
        drop()
        fire()
        now += 1_000
        drop()

        assertEquals(1, reconnecting.attempt)
    }

    @Test
    fun aFirstConnectThatFailsIsNotRetried() {
        failure = IOException("unreachable")
        connectAndRun()

        assertTrue(manager.state.value is ConnectionState.Failed)
        assertTrue(timers.isEmpty())
    }

    @Test
    fun aRefusalIsNotRetried() {
        connectAndRun()
        drop()
        failure = AuthRejectedException()
        fire()

        assertTrue(manager.state.value is ConnectionState.Failed)
        assertEquals(1, timers.size)
    }

    @Test
    fun disconnectStopsRetrying() {
        connectAndRun()
        drop()
        manager.disconnect()

        assertTrue(timers.single().cancelled)
        fire() // A timer that had already started does nothing.
        assertEquals(ConnectionState.Idle, manager.state.value)
        assertEquals(1, sessions.size)
    }

    @Test
    fun switchingTransportRetriesAtOnceWithTheNewOne() {
        connectAndRun()
        drop()
        usbSelected = true

        manager.transportChanged()
        queue.runAll()

        assertTrue(timers.single().cancelled)
        assertEquals(listOf(false, true), usbAttempts)
        assertTrue((manager.state.value as ConnectionState.Connected).usb)
    }

    @Test
    fun switchingTransportLeavesALiveSessionAlone() {
        connectAndRun()
        manager.transportChanged()
        queue.runAll()

        assertEquals(1, sessions.size)
    }

    @Test
    fun nothingLeftToTryEndsInAFailure() {
        connectAndRun()
        drop()
        forgotten = true
        fire()

        assertTrue(manager.state.value is ConnectionState.Failed)
    }

    @Test
    fun theTargetTakesTheAdvertisedPortsOverWifiOnly() {
        val stored = PairedHost(
            host.serverId, "DESKTOP", ByteArray(32), ByteArray(32), listOf("192.168.1.5"), 47810, 50000,
        )
        fun seen(udpPort: Int?) =
            DiscoveredPc(host.serverId, "DESKTOP", listOf("192.168.1.9"), 48000, 1, "0.1.0-alpha", udpPort)

        assertEquals(48001, targetFor(stored, seen(48001), usb = false)?.host?.udpPort)
        assertEquals(47811, targetFor(stored, seen(null), usb = false)?.host?.udpPort)
        assertEquals(50000, targetFor(stored, null, usb = false)?.host?.udpPort)
        assertEquals(47810, targetFor(stored, seen(48001), usb = true)?.host?.port)
        assertNull(targetFor(host, null, usb = false))
        assertFalse(isRetryable(IllegalStateException()))
    }
}
