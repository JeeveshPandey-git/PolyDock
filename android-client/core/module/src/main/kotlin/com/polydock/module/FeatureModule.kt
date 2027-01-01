package com.polydock.module

import com.polydock.protocol.DatagramHeader
import com.polydock.protocol.StreamType
import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.FeatureState
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Whether this side can run a feature, and if not, why. */
data class FeatureAvailability(
    val state: FeatureState,
    val reason: String? = null,
    val setupGuideId: String? = null,
) {
    val canRun: Boolean
        get() = state == FeatureState.FEATURE_STATE_READY || state == FeatureState.FEATURE_STATE_DEGRADED

    companion object {
        val READY = FeatureAvailability(FeatureState.FEATURE_STATE_READY)

        fun unavailable(reason: String, setupGuideId: String? = null) =
            FeatureAvailability(FeatureState.FEATURE_STATE_UNAVAILABLE, reason, setupGuideId)
    }
}

/** An authenticated BULK connection to the PC, for file bytes. */
class BulkConnection(
    val input: InputStream,
    val output: OutputStream,
    private val resource: Closeable,
) : Closeable {
    override fun close() = resource.close()
}

/** The connected PC, as a module sees it. Modules never see sockets. */
interface ModuleSession {
    val sessionId: Long

    /** False once the session has ended; sending then does nothing. */
    val isOpen: Boolean

    /** Blocks on the network. A broken connection ends the session instead of throwing. */
    fun send(message: Envelope)

    /** The payload is copied before this returns. Never call it from the main thread. */
    fun sendDatagram(
        streamType: StreamType,
        streamId: Int,
        flags: Int,
        payload: ByteArray,
        offset: Int,
        length: Int,
    )

    /** Blocks while connecting. The caller closes it. */
    fun openBulk(): BulkConnection = throw IOException("This session has no bulk channel.")
}

/** Never pass keys, PINs, clipboard text, keystrokes or notification text to a log. */
fun interface ModuleLog {
    fun warn(message: String)
}

/** What a module is given once, at initialisation. */
class ModuleContext(val log: ModuleLog)

/**
 * One feature. The host calls [init] once, then [start] and [stop] around each session,
 * and [dispose] at the end. Calls for one session never overlap. They arrive on network
 * threads and must return quickly: start a coroutine for anything slow.
 *
 * An exception from any of these calls disables this module only.
 */
interface IFeatureModule {
    /** Stable and identical on both platforms, for example "input". */
    val id: String

    /**
     * The control messages this module handles. StreamControl is not listed: it is routed
     * by its stream type to the module that claims that stream.
     */
    val controlMessages: Set<Envelope.BodyCase>

    /** The datagram stream types this module handles. */
    val streams: Set<StreamType>

    /** Checks permissions and hardware. Missing ones mean unavailable, not an exception. */
    fun init(context: ModuleContext): FeatureAvailability

    fun start(session: ModuleSession)

    /** Releases everything held for this session. Called once per successful start. */
    fun stop(session: ModuleSession)

    fun onControl(session: ModuleSession, message: Envelope)

    /**
     * The header and payload are reused: read `header.payloadLength` bytes during the call
     * and keep neither. Do not allocate per packet.
     */
    fun onDatagram(session: ModuleSession, header: DatagramHeader, payload: ByteArray)

    /** What the PC says it can do for this feature. */
    fun onPeerStatus(session: ModuleSession, status: FeatureAvailability) {}

    fun dispose() {}
}
