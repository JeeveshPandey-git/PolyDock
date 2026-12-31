package com.polydock.module

import com.polydock.protocol.DatagramHeader
import com.polydock.protocol.StreamType
import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.FeatureStatus
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap

/**
 * The module registry. It runs each module's lifecycle per session, routes control
 * messages and datagrams to the module that claimed them, exchanges FeatureStatus with
 * the PC and contains module failures. Thread safe.
 */
class ModuleHost(private val log: ModuleLog = ModuleLog {}) : Closeable {
    private class Entry(val module: IFeatureModule) {
        val id = module.id

        @Volatile var availability = FeatureAvailability.unavailable("Not initialised.")
    }

    /** Its monitor guards both collections and is held during every module call. */
    private class SessionState {
        val started = LinkedHashSet<Entry>()
        val peer = HashMap<String, FeatureAvailability>()
    }

    private val modules = ArrayList<Entry>()
    private val byMessage = HashMap<Envelope.BodyCase, Entry>()
    private val byStream = arrayOfNulls<Entry>(128)
    private val sessions = ConcurrentHashMap<ModuleSession, SessionState>()

    @Volatile private var initialised = false

    /** Register every module before the first session. */
    @Synchronized
    fun register(module: IFeatureModule) {
        check(!initialised) { "Modules are already initialised." }
        require(modules.none { it.id == module.id }) { "Module '${module.id}' is already registered." }
        for (message in module.controlMessages) {
            require(message !in RESERVED && message !in byMessage) { "Control message $message is not available." }
        }
        for (stream in module.streams) {
            require(stream != StreamType.KEEPALIVE && byStream[stream.id] == null) { "Stream $stream is not available." }
        }

        val entry = Entry(module)
        modules.add(entry)
        module.controlMessages.forEach { byMessage[it] = entry }
        module.streams.forEach { byStream[it.id] = entry }
    }

    /** Safe to call more than once. A module that throws is left unavailable. */
    @Synchronized
    fun initialise() {
        if (initialised) return
        val context = ModuleContext(log)
        for (entry in modules) {
            entry.availability = try {
                entry.module.init(context)
            } catch (failure: Exception) {
                report(entry, "initialise", failure)
                FeatureAvailability.unavailable("The module could not start.")
            }
        }
        initialised = true
    }

    fun availability(featureId: String): FeatureAvailability? = modules.firstOrNull { it.id == featureId }?.availability

    /** What the PC reported for a feature, or null if it has not said. */
    fun peerAvailability(session: ModuleSession, featureId: String): FeatureAvailability? {
        val state = sessions[session] ?: return null
        return synchronized(state) { state.peer[featureId] }
    }

    /** Starts the available modules for a new session, then tells the PC what is available. */
    fun openSession(session: ModuleSession) {
        initialise()
        val state = SessionState()
        sessions[session] = state
        val failed = ArrayList<Entry>()
        synchronized(state) {
            for (entry in modules) {
                // The session can end at any point, including from inside a module's send.
                if (!session.isOpen) break
                if (!entry.availability.canRun) continue
                try {
                    entry.module.start(session)
                    state.started.add(entry)
                } catch (failure: Exception) {
                    report(entry, "start", failure)
                    failed.add(entry)
                }
            }
        }
        failed.forEach(::disable)
        if (!session.isOpen) {
            // A module whose start() ended the session was not yet listed when it closed.
            sessions.remove(session)
            synchronized(state) { stopAll(session, state) }
            return
        }
        modules.forEach { session.send(status(it)) }
    }

    /** False when no running module takes the message. */
    fun dispatchControl(session: ModuleSession, message: Envelope): Boolean {
        val state = sessions[session] ?: return false
        if (message.bodyCase == Envelope.BodyCase.FEATURE_STATUS) {
            receiveStatus(session, state, message.featureStatus)
            return true
        }

        val entry = if (message.bodyCase == Envelope.BodyCase.STREAM) {
            byStream.getOrNull(message.stream.streamType)
        } else {
            byMessage[message.bodyCase]
        } ?: return false

        val failure = synchronized(state) {
            if (entry !in state.started) return false
            runCatching { entry.module.onControl(session, message) }.exceptionOrNull()
        } ?: return true
        fail(entry, "handle a message", failure)
        return false
    }

    /** Called from the receive loop. Allocates nothing unless a module fails. */
    fun dispatchDatagram(session: ModuleSession, header: DatagramHeader, payload: ByteArray): Boolean {
        val entry = byStream[header.streamType.id] ?: return false
        val state = sessions[session] ?: return false
        val failure = synchronized(state) {
            if (entry !in state.started) return false
            try {
                entry.module.onDatagram(session, header, payload)
                null
            } catch (thrown: Exception) {
                thrown
            }
        } ?: return true
        fail(entry, "handle a datagram", failure)
        return false
    }

    /** Stops the modules of a session that ended. Safe to call twice. */
    fun closeSession(session: ModuleSession) {
        val state = sessions.remove(session) ?: return
        synchronized(state) { stopAll(session, state) }
    }

    override fun close() {
        sessions.keys.toList().forEach(::closeSession)
        for (entry in modules) {
            try {
                entry.module.dispose()
            } catch (failure: Exception) {
                report(entry, "dispose", failure)
            }
        }
    }

    private fun receiveStatus(session: ModuleSession, state: SessionState, status: FeatureStatus) {
        // Only features this phone knows are kept, so a PC cannot grow the map.
        val entry = modules.firstOrNull { it.id == status.featureId } ?: return
        val availability = FeatureAvailability(status.state, status.reason, status.setupGuideId)
        val failure = synchronized(state) {
            state.peer[entry.id] = availability
            if (entry !in state.started) return
            runCatching { entry.module.onPeerStatus(session, availability) }.exceptionOrNull()
        } ?: return
        fail(entry, "handle the PC's status", failure)
    }

    /** Errors such as a broken JVM are not a module's fault and are passed on. */
    private fun fail(entry: Entry, action: String, failure: Throwable) {
        if (failure !is Exception) throw failure
        report(entry, action, failure)
        disable(entry)
    }

    /** Marks a failed module unavailable, stops it and tells the PC. */
    private fun disable(entry: Entry) {
        entry.availability = FeatureAvailability.unavailable("The module stopped after an error.")
        for ((session, state) in sessions) {
            val stopped = synchronized(state) { stopIfStarted(session, state, entry) }
            if (stopped) session.send(status(entry))
        }
    }

    private fun stopAll(session: ModuleSession, state: SessionState) =
        state.started.toList().asReversed().forEach { stopIfStarted(session, state, it) }

    private fun stopIfStarted(session: ModuleSession, state: SessionState, entry: Entry): Boolean {
        if (!state.started.remove(entry)) return false
        try {
            entry.module.stop(session)
        } catch (failure: Exception) {
            report(entry, "stop", failure)
        }
        return true
    }

    private fun status(entry: Entry): Envelope {
        val availability = entry.availability
        return Envelope.newBuilder().setFeatureStatus(
            FeatureStatus.newBuilder()
                .setFeatureId(entry.id)
                .setState(availability.state)
                .setReason(availability.reason.orEmpty())
                .setSetupGuideId(availability.setupGuideId.orEmpty()),
        ).build()
    }

    // The type only: an exception message could quote what the user typed or copied.
    private fun report(entry: Entry, action: String, failure: Throwable) =
        log.warn("Module '${entry.id}' failed to $action: ${failure.javaClass.simpleName}.")

    private companion object {
        val RESERVED = setOf(
            Envelope.BodyCase.BODY_NOT_SET,
            Envelope.BodyCase.HELLO,
            Envelope.BodyCase.CHALLENGE,
            Envelope.BodyCase.AUTH,
            Envelope.BodyCase.AUTH_OK,
            Envelope.BodyCase.VERSION_MISMATCH,
            Envelope.BodyCase.PAIRING,
            Envelope.BodyCase.PING,
            Envelope.BodyCase.PONG,
            Envelope.BodyCase.ERROR,
            Envelope.BodyCase.FEATURE_STATUS,
            Envelope.BodyCase.STREAM,
        )
    }
}
