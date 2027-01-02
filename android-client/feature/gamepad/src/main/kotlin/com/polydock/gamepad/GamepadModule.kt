package com.polydock.gamepad

import com.polydock.module.FeatureAvailability
import com.polydock.module.IFeatureModule
import com.polydock.module.ModuleContext
import com.polydock.module.ModuleSession
import com.polydock.protocol.DatagramHeader
import com.polydock.protocol.GamepadState
import com.polydock.protocol.StreamType
import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.GamepadAttach
import com.polydock.protocol.v1.GamepadDetach
import com.polydock.protocol.v1.GamepadDriverState
import com.polydock.protocol.v1.GamepadMessage
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock
import kotlin.math.roundToInt

/** What the screen needs to know about the connected PC. */
data class GamepadPeerState(
    /** Zero when there is no session. */
    val sessionId: Long = 0,
    /** UNSPECIFIED until the PC has said, or if it has no Gamepad module. */
    val driver: GamepadDriverState = GamepadDriverState.GAMEPAD_DRIVER_STATE_UNSPECIFIED,
    val reason: String = "",
) {
    val attached: Boolean get() = sessionId != 0L
}

/**
 * The phone side of the virtual gamepad (PROTOCOL.md section 11). [attach] and [detach]
 * follow the gamepad screen. Every call is safe from the main thread: a sender thread does
 * the network work. State is sent on change and repeated while the PC's controller is plugged in.
 *
 * [threaded] is false in tests, which call [drain] themselves.
 */
class GamepadModule(
    private val threaded: Boolean = true,
    private val clockNanos: () -> Long = System::nanoTime,
) : IFeatureModule {
    override val id = ID
    override val controlMessages = setOf(Envelope.BodyCase.GAMEPAD)
    override val streams = setOf(StreamType.CONTROLLER_STATE)

    private val lock = ReentrantLock()
    private val work = lock.newCondition()

    // Guarded by the lock. A null entry in the queue stands for one neutral state packet.
    private val queue = ArrayDeque<Envelope?>()
    private var session: ModuleSession? = null
    private var wanted = false
    private var streaming = false
    private var dirty = false
    private var lastSent = 0L
    private var sequence = 0L
    private val controls = GamepadState()

    /** Buttons pressed since the last packet, so a very short tap is still sent. */
    private var latched = 0

    @Volatile private var disposed = false

    // Used by the sending thread only, so a state packet allocates nothing.
    private val outgoing = GamepadState()
    private val payload = ByteArray(GamepadState.SIZE)

    @Volatile
    var state = GamepadPeerState()
        private set

    /** Called on network threads. */
    @Volatile var onStateChanged: ((GamepadPeerState) -> Unit)? = null

    /** Motor strengths 0 to 255; both zero means stop. Called on any thread. */
    @Volatile var onRumble: ((large: Int, small: Int) -> Unit)? = null

    override fun init(context: ModuleContext): FeatureAvailability {
        if (threaded) thread(isDaemon = true, name = "polydock-gamepad") { sendLoop() }
        return FeatureAvailability.READY
    }

    override fun start(session: ModuleSession) {
        lock.withLock {
            this.session = session
            queue.clear()
            streaming = false
            sequence = 0
            neutralise()
        }
        // The attach follows when the PC says it is ready.
        publish(GamepadPeerState(session.sessionId))
    }

    /** The PC unplugs its controller by itself, so only local state is dropped here. */
    override fun stop(session: ModuleSession) {
        val wasCurrent = lock.withLock {
            if (this.session !== session) return@withLock false
            this.session = null
            queue.clear()
            streaming = false
            neutralise()
            true
        }
        if (!wasCurrent) return
        rumble(0, 0)
        publish(GamepadPeerState())
    }

    override fun onControl(session: ModuleSession, message: Envelope) {
        val gamepad = message.gamepad
        if (gamepad.hasRumble()) {
            val wantedNow = lock.withLock { wanted }
            if (wantedNow) rumble(gamepad.rumble.largeMotor, gamepad.rumble.smallMotor)
            return
        }
        if (!gamepad.hasStatus()) return

        val driver = gamepad.status.state
        val attached = driver == GamepadDriverState.GAMEPAD_DRIVER_STATE_ATTACHED
        lock.withLock {
            streaming = wanted && attached
            if (streaming) dirty = true
            if (wanted && driver == GamepadDriverState.GAMEPAD_DRIVER_STATE_READY) queue.addLast(attachMessage())
            work.signal()
        }
        if (!attached) rumble(0, 0)
        publish(GamepadPeerState(session.sessionId, driver, gamepad.status.reason))
    }

    override fun onDatagram(session: ModuleSession, header: DatagramHeader, payload: ByteArray) = Unit

    override fun dispose() {
        disposed = true
        lock.withLock { work.signalAll() }
    }

    /** The gamepad screen is showing. */
    fun attach() {
        lock.withLock {
            if (wanted) return
            wanted = true
            if (session != null) queue.addLast(attachMessage())
            work.signal()
        }
    }

    /** The gamepad screen was left: a last neutral state, then the detach request. */
    fun detach() {
        lock.withLock {
            if (!wanted) return
            wanted = false
            streaming = false
            neutralise()
            if (session != null) {
                queue.addLast(null)
                queue.addLast(wrap { setDetach(GamepadDetach.getDefaultInstance()) })
            }
            work.signal()
        }
        rumble(0, 0)
    }

    /** [button] is one GamepadButtons bit. */
    fun button(button: Int, down: Boolean) = change {
        if (down) {
            controls.buttons = controls.buttons or button
            latched = latched or button
            true
        } else {
            controls.buttons = controls.buttons and button.inv()
            // A tap that has not been sent yet goes out first; the release follows with the
            // next repeat, so the PC sees the button down for a moment.
            (latched and button) == 0
        }
    }

    /** Both from -1 to 1, right and up positive. */
    fun leftStick(x: Float, y: Float) = change {
        controls.leftX = axis(x)
        controls.leftY = axis(y)
        true
    }

    fun rightStick(x: Float, y: Float) = change {
        controls.rightX = axis(x)
        controls.rightY = axis(y)
        true
    }

    /** 0 to 255. */
    fun leftTrigger(value: Int) = change {
        controls.leftTrigger = value.coerceIn(0, 255)
        true
    }

    fun rightTrigger(value: Int) = change {
        controls.rightTrigger = value.coerceIn(0, 255)
        true
    }

    /** Sends what is waiting and at most one state packet. Only one thread may call it. */
    fun drain() {
        while (true) {
            var message: Envelope? = null
            var isState = false
            var target: ModuleSession? = null
            var last = false
            lock.withLock {
                target = session ?: return
                if (queue.isNotEmpty()) {
                    val next = queue.removeFirst()
                    if (next == null) {
                        fill(neutral = true)
                        isState = true
                    } else {
                        message = next
                    }
                } else if (stateDue()) {
                    fill(neutral = false)
                    isState = true
                    last = true
                } else {
                    return
                }
            }
            val to = target ?: return
            if (isState) to.sendDatagram(StreamType.CONTROLLER_STATE, 0, 0, payload, 0, payload.size)
            message?.let(to::send)
            if (last) return
        }
    }

    private fun sendLoop() {
        while (!disposed) {
            lock.withLock {
                while (!disposed && !(session != null && (queue.isNotEmpty() || stateDue()))) {
                    if (session != null && streaming) {
                        work.await(REPEAT_NANOS - (clockNanos() - lastSent), TimeUnit.NANOSECONDS)
                    } else {
                        work.await()
                    }
                }
            }
            // A failed send ends the session; this thread has to outlive it.
            if (!disposed) runCatching { drain() }
        }
    }

    // The next three are called with the lock held.

    private fun stateDue() = streaming && (dirty || clockNanos() - lastSent >= REPEAT_NANOS)

    private fun fill(neutral: Boolean) {
        outgoing.sequence = ++sequence
        outgoing.buttons = if (neutral) 0 else controls.buttons or latched
        outgoing.leftTrigger = if (neutral) 0 else controls.leftTrigger
        outgoing.rightTrigger = if (neutral) 0 else controls.rightTrigger
        outgoing.leftX = if (neutral) 0 else controls.leftX
        outgoing.leftY = if (neutral) 0 else controls.leftY
        outgoing.rightX = if (neutral) 0 else controls.rightX
        outgoing.rightY = if (neutral) 0 else controls.rightY
        outgoing.write(payload)
        latched = 0
        dirty = false
        lastSent = clockNanos()
    }

    private fun neutralise() {
        controls.buttons = 0
        controls.leftTrigger = 0
        controls.rightTrigger = 0
        controls.leftX = 0
        controls.leftY = 0
        controls.rightX = 0
        controls.rightY = 0
        latched = 0
        dirty = false
    }

    /** [apply] returns true if the change should be sent at once. */
    private fun change(apply: () -> Boolean) {
        lock.withLock {
            if (!wanted) return
            if (apply()) {
                dirty = true
                work.signal()
            }
        }
    }

    private fun axis(value: Float) = (value.coerceIn(-1f, 1f) * Short.MAX_VALUE.toInt()).roundToInt()

    private fun attachMessage() = wrap { setAttach(GamepadAttach.getDefaultInstance()) }

    private fun wrap(build: GamepadMessage.Builder.() -> Unit): Envelope =
        Envelope.newBuilder().setGamepad(GamepadMessage.newBuilder().apply(build)).build()

    private fun rumble(large: Int, small: Int) {
        onRumble?.invoke(large.coerceIn(0, 255), small.coerceIn(0, 255))
    }

    private fun publish(next: GamepadPeerState) {
        state = next
        onStateChanged?.invoke(next)
    }

    companion object {
        const val ID = "gamepad"

        /** A little over 60 packets a second. */
        const val REPEAT_NANOS = 15_000_000L
    }
}
