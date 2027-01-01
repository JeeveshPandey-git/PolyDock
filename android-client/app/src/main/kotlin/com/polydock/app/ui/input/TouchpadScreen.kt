package com.polydock.app.ui.input

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.polydock.app.ui.MainViewModel
import com.polydock.input.Finger
import com.polydock.input.TouchpadEngine
import com.polydock.input.TouchpadOutput
import com.polydock.protocol.v1.InputAction
import com.polydock.protocol.v1.PointerButton

/** Does not scroll, so every drag on the pad belongs to the pad. */
@Composable
fun TouchpadScreen(model: MainViewModel) {
    val input = model.input
    val peer = rememberPeerState(input)
    var dragLock by remember { mutableStateOf(false) }
    // A new session starts with nothing held.
    LaunchedEffect(peer.sessionId) { dragLock = false }

    fun setDragLock(on: Boolean) {
        dragLock = on
        input.button(
            PointerButton.POINTER_BUTTON_LEFT,
            if (on) InputAction.INPUT_ACTION_DOWN else InputAction.INPUT_ACTION_UP,
        )
    }

    val engine = remember {
        TouchpadEngine(object : TouchpadOutput {
            override fun move(dx: Float, dy: Float) = input.move(dx, dy)

            override fun scroll(x: Float, y: Float) = input.scroll(x, y)

            override fun tap(button: PointerButton) {
                // A tap ends a drag lock instead of clicking.
                if (dragLock) setDragLock(false) else input.button(button, InputAction.INPUT_ACTION_TAP)
            }
        })
    }
    engine.sensitivity = model.sensitivity
    engine.tapToClick = model.tapToClick

    // Leaving the screen or the app must not leave anything held down.
    LifecycleStartEffect(Unit) {
        onStopOrDispose {
            input.releaseAll()
            dragLock = false
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = model::back) { Text("Back") }
            Text("Touchpad", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 8.dp))
        }
        PeerNotice(peer)

        Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.weight(1f).fillMaxHeight().pointerInput(engine) {
                    awaitPointerEventScope {
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val fingers = event.changes.filter { it.pressed }.map {
                                    Finger(it.id.value, it.position.x / density, it.position.y / density)
                                }
                                engine.onTouch(fingers, event.changes.first().uptimeMillis)
                                event.changes.forEach { it.consume() }
                            }
                        } finally {
                            engine.cancel()
                        }
                    }
                },
            ) {}
            // One-finger scrolling, which also works in the emulator.
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.width(44.dp).fillMaxHeight().pointerInput(Unit) {
                    detectVerticalDragGestures { change, amount ->
                        change.consume()
                        input.scroll(0f, amount / density * TouchpadEngine.SCROLL_UNITS_PER_DP)
                    }
                },
            ) {
                Box(contentAlignment = Alignment.Center) { Text("↕") }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val buttons = listOf(
                "Left" to PointerButton.POINTER_BUTTON_LEFT,
                "Middle" to PointerButton.POINTER_BUTTON_MIDDLE,
                "Right" to PointerButton.POINTER_BUTTON_RIGHT,
            )
            for ((label, button) in buttons) {
                HoldButton(label, Modifier.weight(1f)) { down ->
                    // Releasing the left button also ends a drag lock.
                    if (!down && button == PointerButton.POINTER_BUTTON_LEFT) dragLock = false
                    input.button(button, if (down) InputAction.INPUT_ACTION_DOWN else InputAction.INPUT_ACTION_UP)
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = dragLock, onClick = { setDragLock(!dragLock) }, label = { Text("Drag lock") })
            FilterChip(
                selected = model.tapToClick,
                onClick = { model.changeTapToClick(!model.tapToClick) },
                label = { Text("Tap to click") },
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Speed", modifier = Modifier.padding(end = 12.dp))
            Slider(
                value = model.sensitivity,
                onValueChange = model::changeSensitivity,
                valueRange = 0.3f..3f,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Down when touched and up when let go, so a button can be held while another finger drags. */
@Composable
private fun HoldButton(label: String, modifier: Modifier, onChange: (down: Boolean) -> Unit) {
    val change by rememberUpdatedState(onChange)
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.height(56.dp).pointerInput(Unit) {
            detectTapGestures(onPress = {
                change(true)
                try {
                    tryAwaitRelease()
                } finally {
                    change(false)
                }
            })
        },
    ) {
        Box(contentAlignment = Alignment.Center) { Text(label) }
    }
}
