package com.polydock.input

import com.polydock.module.FeatureAvailability
import com.polydock.module.IFeatureModule
import com.polydock.module.ModuleContext
import com.polydock.module.ModuleSession
import com.polydock.protocol.DatagramHeader
import com.polydock.protocol.PointerMotion
import com.polydock.protocol.StreamType
import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.InputAction
import com.polydock.protocol.v1.InputKey
import com.polydock.protocol.v1.InputMessage
import com.polydock.protocol.v1.InputPointerButton
import com.polydock.protocol.v1.InputPresentation
import com.polydock.protocol.v1.InputReleaseAll
import com.polydock.protocol.v1.InputText
import com.polydock.protocol.v1.KeyCode
import com.polydock.protocol.v1.PointerButton
import com.polydock.protocol.v1.PresentationAction
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock
import kotlin.math.abs

/** What the screens need to know about the connected PC. */
data class InputPeerState(
    /** Zero when there is no session. */
    val sessionId: Long = 0,
    /** False while the PC's safety toggle is off. */
    val enabled: Boolean = false,
    /** InputCapability bits; zero until the PC has said, or if it has no Input module. */
    val capabilities: Int = 0,
) {
    val attached: Boolean get() = sessionId != 0L
}

/**
 * Touchpad, keyboard and presentation remote (PROTOCOL.md section 9). Every call is safe
 * from the main thread: a sender thread does the network work, in the order of the calls.
 * Motion that arrives faster than it can be sent is added together, never queued.
 *
 * [threaded] is false in tests, which call [drain] themselves.
 */
class InputModule(private val threaded: Boolean = true) : IFeatureModule {
    override val id = ID
    override val controlMessages = setOf(Envelope.BodyCase.INPUT)
    override val streams = setOf(StreamType.POINTER_MOTION)

    /** [motionBefore] was made before the message, so it is sent first. */
    private class Pending(val message: Envelope, val motionBefore: IntArray?)

    private val lock = ReentrantLock()
    private val work = lock.newCondition()
    private val queue = ArrayDeque<Pending>()

    // Not yet sent: motion in 1/16 pixel and scroll in wheel units, with their fractions.
    private var pendingX = 0f
    private var pendingY = 0f
    private var pendingScrollX = 0f
    private var pendingScrollY = 0f
    private var session: ModuleSession? = null

    @Volatile private var disposed = false

    // Used by the sending thread only, so motion allocates nothing per packet.
    private val motion = IntArray(4)
    private val payload = ByteArray(PointerMotion.SIZE)

    @Volatile
    var state = InputPeerState()
        private set

    /** Called on network threads. */
    @Volatile var onStateChanged: ((InputPeerState) -> Unit)? = null

    override fun init(context: ModuleContext): FeatureAvailability {
        if (threaded) thread(isDaemon = true, name = "polydock-input") { sendLoop() }
        return FeatureAvailability.READY
    }

    override fun start(session: ModuleSession) {
        lock.withLock {
            clear()
            this.session = session
        }
        publish(InputPeerState(sessionId = session.sessionId))
    }

    /** The PC releases what this phone held, so only local state is dropped here. */
    override fun stop(session: ModuleSession) {
        val wasCurrent = lock.withLock {
            if (this.session !== session) return@withLock false
            this.session = null
            clear()
            true
        }
        if (wasCurrent) publish(InputPeerState())
    }

    override fun onControl(session: ModuleSession, message: Envelope) {
        if (!message.input.hasState()) return
        val told = message.input.state
        publish(InputPeerState(session.sessionId, told.enabled, told.capabilities))
    }

    override fun onDatagram(session: ModuleSession, header: DatagramHeader, payload: ByteArray) = Unit

    override fun dispose() {
        disposed = true
        lock.withLock { work.signalAll() }
    }

    /** Pixels on the PC, right and down positive. */
    fun move(dx: Float, dy: Float) = addMotion {
        pendingX += dx * PointerMotion.UNITS_PER_PIXEL
        pendingY += dy * PointerMotion.UNITS_PER_PIXEL
    }

    /** Wheel units (120 per notch), right and up positive. */
    fun scroll(x: Float, y: Float) = addMotion {
        pendingScrollX += x
        pendingScrollY += y
    }

    fun button(button: PointerButton, action: InputAction) = enqueue {
        setPointerButton(InputPointerButton.newBuilder().setButton(button).setAction(action))
    }

    /** [modifiers] is a set of InputModifier bits, used with TAP. */
    fun key(key: KeyCode, action: InputAction = InputAction.INPUT_ACTION_TAP, modifiers: Int = 0) = enqueue {
        setKey(InputKey.newBuilder().setKey(key).setAction(action).setModifiers(modifiers))
    }

    /** A shortcut such as Ctrl+C. [character] is an ASCII letter or digit. */
    fun shortcut(character: Char, modifiers: Int) = enqueue {
        setKey(
            InputKey.newBuilder()
                .setCharacter(character.code)
                .setAction(InputAction.INPUT_ACTION_TAP)
                .setModifiers(modifiers),
        )
    }

    fun text(text: String) {
        var start = 0
        while (start < text.length) {
            var end = minOf(start + TEXT_CHUNK, text.length)
            // Never split a surrogate pair between two messages.
            if (end < text.length && text[end - 1].isHighSurrogate()) end--
            val chunk = text.substring(start, end)
            enqueue { setText(InputText.newBuilder().setText(chunk)) }
            start = end
        }
    }

    fun presentation(action: PresentationAction) = enqueue {
        setPresentation(InputPresentation.newBuilder().setAction(action))
    }

    fun releaseAll() = enqueue { setReleaseAll(InputReleaseAll.getDefaultInstance()) }

    /** Sends everything waiting. Only one thread may call it. */
    fun drain() {
        while (true) {
            var target: ModuleSession? = null
            var message: Envelope? = null
            var hasMotion = false
            lock.withLock {
                target = session ?: return
                val next = queue.removeFirstOrNull()
                if (next == null) {
                    hasMotion = takeMotion(motion)
                } else {
                    message = next.message
                    next.motionBefore?.let {
                        it.copyInto(motion)
                        hasMotion = true
                    }
                }
            }
            if (message == null && !hasMotion) return
            val to = target ?: return
            if (hasMotion) {
                PointerMotion.write(payload, motion[0], motion[1], motion[2], motion[3])
                to.sendDatagram(StreamType.POINTER_MOTION, 0, 0, payload, 0, payload.size)
            }
            message?.let(to::send)
        }
    }

    private fun sendLoop() {
        while (!disposed) {
            lock.withLock {
                while (!disposed && !hasWork()) work.await()
            }
            // A failed send ends the session; this thread has to outlive it.
            if (!disposed) runCatching { drain() }
        }
    }

    private inline fun addMotion(add: () -> Unit) = lock.withLock {
        if (session == null) return@withLock
        add()
        work.signal()
    }

    private inline fun enqueue(build: InputMessage.Builder.() -> Unit) {
        val envelope = Envelope.newBuilder().setInput(InputMessage.newBuilder().apply(build)).build()
        lock.withLock {
            if (session == null) return
            val before = IntArray(4)
            queue.addLast(Pending(envelope, before.takeIf { takeMotion(it) }))
            work.signal()
        }
    }

    private fun hasWork() = session != null && (
        queue.isNotEmpty() || abs(pendingX) >= 1 || abs(pendingY) >= 1 ||
            abs(pendingScrollX) >= 1 || abs(pendingScrollY) >= 1
        )

    /** Moves the whole units out of the pending amounts. Call with the lock held. */
    private fun takeMotion(into: IntArray): Boolean {
        into[0] = whole(pendingX).also { pendingX -= it }
        into[1] = whole(pendingY).also { pendingY -= it }
        into[2] = whole(pendingScrollX).also { pendingScrollX -= it }
        into[3] = whole(pendingScrollY).also { pendingScrollY -= it }
        return into[0] != 0 || into[1] != 0 || into[2] != 0 || into[3] != 0
    }

    private fun whole(value: Float) = value.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())

    private fun clear() {
        queue.clear()
        pendingX = 0f
        pendingY = 0f
        pendingScrollX = 0f
        pendingScrollY = 0f
    }

    private fun publish(next: InputPeerState) {
        state = next
        onStateChanged?.invoke(next)
    }

    companion object {
        const val ID = "input"
        private const val TEXT_CHUNK = 500
    }
}
