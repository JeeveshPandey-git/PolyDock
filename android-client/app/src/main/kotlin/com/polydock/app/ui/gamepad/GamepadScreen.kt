package com.polydock.app.ui.gamepad

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.polydock.app.ui.MainViewModel
import com.polydock.gamepad.GamepadModule
import com.polydock.gamepad.GamepadPeerState
import com.polydock.protocol.GamepadButtons
import com.polydock.protocol.v1.GamepadDriverState
import kotlin.math.roundToInt

// The controls are laid out on a canvas of this size, in dp, which is then scaled to fit.
private const val CANVAS_WIDTH = 640
private const val CANVAS_HEIGHT = 300
private const val STICK_SIZE = 130
private const val KNOB_SIZE = 56

/** How far from the middle of the D-pad, as a part of its width, a direction starts. */
private const val DPAD_DEAD_ZONE = 1f / 6f

/** An Xbox style controller. The PC's virtual controller exists only while this is showing. */
@Composable
fun GamepadScreen(model: MainViewModel) {
    val module = model.gamepad
    val context = LocalContext.current
    val rumble = remember(context) { Rumble(context.applicationContext) }
    var peer by remember { mutableStateOf(module.state) }

    DisposableEffect(module) {
        module.onStateChanged = { peer = it }
        module.onRumble = rumble::play
        peer = module.state
        onDispose {
            module.onStateChanged = null
            module.onRumble = null
            rumble.stop()
        }
    }
    // Leaving the screen, or the app, unplugs the controller.
    LifecycleStartEffect(module) {
        module.attach()
        onStopOrDispose {
            module.detach()
            rumble.stop()
        }
    }

    val activity = context as? Activity
    DisposableEffect(activity) {
        val previous = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose {
            if (activity != null && previous != null) activity.requestedOrientation = previous
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = model::back) { Text("Back") }
            Text(
                statusText(peer),
                color = if (peer.driver == GamepadDriverState.GAMEPAD_DRIVER_STATE_ATTACHED) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            val scale = minOf(maxWidth / CANVAS_WIDTH.dp, maxHeight / CANVAS_HEIGHT.dp)
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density * scale, fontScale = 1f)) {
                Box(modifier = Modifier.size(CANVAS_WIDTH.dp, CANVAS_HEIGHT.dp)) {
                    Controls(module)
                }
            }
        }
    }
}

private fun statusText(peer: GamepadPeerState): String {
    if (!peer.attached) return "Not connected."
    return when (peer.driver) {
        GamepadDriverState.GAMEPAD_DRIVER_STATE_ATTACHED -> "Connected"
        GamepadDriverState.GAMEPAD_DRIVER_STATE_READY -> "Ready"
        GamepadDriverState.GAMEPAD_DRIVER_STATE_DRIVER_MISSING ->
            "ViGEmBus missing: ${peer.reason.ifEmpty { "install it on the PC." }}"
        GamepadDriverState.GAMEPAD_DRIVER_STATE_DISABLED -> "Input disabled on the PC."
        GamepadDriverState.GAMEPAD_DRIVER_STATE_ERROR -> peer.reason.ifEmpty { "The PC's controller failed." }
        else -> "Waiting for the PC. Update PolyDock on the PC if this stays."
    }
}

@Composable
private fun Controls(module: GamepadModule) {
    val pill = RoundedCornerShape(12.dp)

    // Shoulders. The triggers are on or off: a touch screen gives no travel.
    PadButton("LT", 0, 0, 96, 44, pill) { module.leftTrigger(if (it) 255 else 0) }
    PadButton("LB", 104, 0, 96, 44, pill) { module.button(GamepadButtons.LEFT_SHOULDER, it) }
    PadButton("RB", 440, 0, 96, 44, pill) { module.button(GamepadButtons.RIGHT_SHOULDER, it) }
    PadButton("RT", 544, 0, 96, 44, pill) { module.rightTrigger(if (it) 255 else 0) }

    Stick("L", 16, 60, module::leftStick)
    DPad(module, 152, 178, 116)
    Stick("R", 372, 170, module::rightStick)

    PadButton("Y", 538, 56, 48, 48, CircleShape) { module.button(GamepadButtons.Y, it) }
    PadButton("X", 494, 100, 48, 48, CircleShape) { module.button(GamepadButtons.X, it) }
    PadButton("B", 582, 100, 48, 48, CircleShape) { module.button(GamepadButtons.B, it) }
    PadButton("A", 538, 144, 48, 48, CircleShape) { module.button(GamepadButtons.A, it) }

    PadButton("Back", 232, 72, 60, 36, pill) { module.button(GamepadButtons.BACK, it) }
    PadButton("Guide", 296, 66, 48, 48, CircleShape) { module.button(GamepadButtons.GUIDE, it) }
    PadButton("Start", 348, 72, 60, 36, pill) { module.button(GamepadButtons.START, it) }

    // Stick clicks.
    PadButton("LS", 260, 130, 56, 36, pill) { module.button(GamepadButtons.LEFT_THUMB, it) }
    PadButton("RS", 324, 130, 56, 36, pill) { module.button(GamepadButtons.RIGHT_THUMB, it) }
}

/**
 * Follows the finger that touched this control until it lifts. Each control tracks its own
 * finger, so several can be held at once. [onRelease] also runs if the control goes away.
 */
private fun Modifier.held(
    key: Any,
    onPosition: (Offset, IntSize) -> Unit,
    onRelease: () -> Unit,
) = pointerInput(key) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        down.consume()
        try {
            onPosition(down.position, size)
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                change.consume()
                onPosition(change.position, size)
            }
        } finally {
            onRelease()
        }
    }
}

@Composable
private fun PadButton(
    label: String,
    x: Int,
    y: Int,
    width: Int,
    height: Int,
    shape: Shape,
    onChange: (Boolean) -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .offset(x.dp, y.dp)
            .size(width.dp, height.dp)
            .clip(shape)
            .background(if (pressed) colors.primary else colors.surfaceVariant)
            .held(
                key = label,
                onPosition = { _, _ ->
                    if (!pressed) {
                        pressed = true
                        onChange(true)
                    }
                },
                onRelease = {
                    pressed = false
                    onChange(false)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (pressed) colors.onPrimary else colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

/** [onMove] takes -1 to 1, right and up positive. */
@Composable
private fun Stick(label: String, x: Int, y: Int, onMove: (Float, Float) -> Unit) {
    // Where the knob is, inside the unit circle, with y downwards as on screen.
    var knob by remember { mutableStateOf(Offset.Zero) }
    var touched by remember { mutableStateOf(false) }
    val shown by animateOffsetAsState(knob, if (touched) snap() else spring(), label = label)
    val travel = (STICK_SIZE - KNOB_SIZE) / 2
    val colors = MaterialTheme.colorScheme

    Box(
        modifier = Modifier
            .offset(x.dp, y.dp)
            .size(STICK_SIZE.dp)
            .clip(CircleShape)
            .background(colors.surfaceVariant)
            .held(
                key = label,
                onPosition = { position, size ->
                    val radius = size.width / 2f
                    var point = (position - Offset(radius, radius)) / (size.width * travel / STICK_SIZE.toFloat())
                    val length = point.getDistance()
                    if (length > 1f) point /= length
                    touched = true
                    knob = point
                    onMove(point.x, -point.y)
                },
                onRelease = {
                    touched = false
                    knob = Offset.Zero
                    onMove(0f, 0f)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .offset {
                    val reach = travel.dp.toPx()
                    IntOffset((shown.x * reach).roundToInt(), (shown.y * reach).roundToInt())
                }
                .size(KNOB_SIZE.dp)
                .clip(CircleShape)
                .background(colors.primary),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, color = colors.onPrimary)
        }
    }
}

/** One control for all four directions, so a thumb can roll between them and hit diagonals. */
@Composable
private fun DPad(module: GamepadModule, x: Int, y: Int, width: Int) {
    var mask by remember { mutableIntStateOf(0) }
    val colors = MaterialTheme.colorScheme

    fun hold(next: Int) {
        for (bit in intArrayOf(GamepadButtons.UP, GamepadButtons.DOWN, GamepadButtons.LEFT, GamepadButtons.RIGHT)) {
            if ((next and bit) != (mask and bit)) module.button(bit, (next and bit) != 0)
        }
        mask = next
    }

    Canvas(
        modifier = Modifier
            .offset(x.dp, y.dp)
            .size(width.dp)
            .held(
                key = module,
                onPosition = { position, size ->
                    val across = position.x / size.width - 0.5f
                    val down = position.y / size.height - 0.5f
                    var next = 0
                    if (down < -DPAD_DEAD_ZONE) next = next or GamepadButtons.UP
                    if (down > DPAD_DEAD_ZONE) next = next or GamepadButtons.DOWN
                    if (across < -DPAD_DEAD_ZONE) next = next or GamepadButtons.LEFT
                    if (across > DPAD_DEAD_ZONE) next = next or GamepadButtons.RIGHT
                    hold(next)
                },
                onRelease = { hold(0) },
            ),
    ) {
        val third = size.width / 3
        fun cell(column: Int, row: Int, bit: Int) = drawRect(
            color = if ((mask and bit) != 0) colors.primary else colors.surfaceVariant,
            topLeft = Offset(column * third, row * third),
            size = Size(third, third),
        )
        cell(1, 0, GamepadButtons.UP)
        cell(0, 1, GamepadButtons.LEFT)
        cell(1, 1, 0)
        cell(2, 1, GamepadButtons.RIGHT)
        cell(1, 2, GamepadButtons.DOWN)
    }
}

/** The phone's vibrator, doing nothing on a device without one. */
private class Rumble(context: Context) {
    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            context.getSystemService(Vibrator::class.java)
        }

    /** Motor strengths 0 to 255; both zero stops. */
    fun play(large: Int, small: Int) {
        runCatching {
            val device = vibrator?.takeIf { it.hasVibrator() } ?: return
            // The small motor is the weaker one.
            val strength = maxOf(large, (small * 7 + 9) / 10)
            if (strength <= 0) {
                device.cancel()
            } else {
                val amplitude = if (device.hasAmplitudeControl()) {
                    strength.coerceAtMost(255)
                } else {
                    VibrationEffect.DEFAULT_AMPLITUDE
                }
                device.vibrate(VibrationEffect.createOneShot(HOLD_MS, amplitude))
            }
        }
    }

    fun stop() = play(0, 0)

    private companion object {
        /** The PC reports changes only, so each vibration runs until the next one. */
        const val HOLD_MS = 10_000L
    }
}
