package com.polydock.app.ui.input

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.polydock.input.InputModule
import com.polydock.input.InputPeerState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The PC's state, kept current while a control screen is showing. */
@Composable
fun rememberPeerState(input: InputModule): InputPeerState {
    var state by remember { mutableStateOf(input.state) }
    DisposableEffect(input) {
        input.onStateChanged = { state = it }
        state = input.state
        onDispose { input.onStateChanged = null }
    }
    return state
}

/** Says why nothing is happening, when that is so. */
@Composable
fun PeerNotice(peer: InputPeerState) {
    val notice = when {
        !peer.attached -> "Not connected."
        peer.capabilities == 0 -> "Waiting for the PC. Update PolyDock on the PC if this stays."
        !peer.enabled -> "Input control is switched off on the PC."
        else -> return
    }
    Text(notice, color = MaterialTheme.colorScheme.error)
}

/**
 * Runs an action now, or 3 seconds later when [delayed]. The delay gives time to click into
 * another window, which matters when the emulator runs on the PC being controlled.
 */
@Composable
fun rememberSender(delayed: Boolean): (() -> Unit) -> Unit {
    val scope = rememberCoroutineScope()
    return { action ->
        if (delayed) {
            scope.launch {
                delay(3_000)
                action()
            }
        } else {
            action()
        }
    }
}
