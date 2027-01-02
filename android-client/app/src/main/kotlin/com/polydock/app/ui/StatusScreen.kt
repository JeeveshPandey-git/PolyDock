package com.polydock.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.polydock.app.connection.ConnectionState

@Composable
fun StatusScreen(model: MainViewModel, connection: ConnectionState) {
    Page(title = "Connection", onBack = { model.show(Screen.Home) }) {
        when (connection) {
            ConnectionState.Idle -> Text("Not connected.")

            is ConnectionState.Connecting -> {
                CircularProgressIndicator()
                Text("Connecting to ${connection.pcName} over ${transport(connection.usb)}…")
                Button(onClick = model::disconnect) { Text("Cancel") }
            }

            is ConnectionState.Connected -> {
                Button(onClick = { model.show(Screen.Touchpad) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Touchpad")
                }
                Button(onClick = { model.show(Screen.Keyboard) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Keyboard")
                }
                Button(onClick = { model.show(Screen.Presenter) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Presentation remote")
                }
                Button(onClick = { model.show(Screen.Gamepad) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Gamepad")
                }
                Button(onClick = { model.show(Screen.Sync) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Clipboard & Files")
                }
                Panel {
                    Fact("Connected to", connection.pcName)
                    Fact("Transport", "${transport(connection.usb)} · ${connection.address}")
                    Fact("PC version", "${connection.pcVersionName} ${connection.pcCodename}".trim())
                    Fact("Ping", connection.roundTripMillis?.let { "$it ms" } ?: "Measuring…")
                    Fact("Real-time channel", if (connection.datagramsAlive) "Receiving" else "Nothing received yet")
                }
                // The first status arrives with a ping, so this is not shown while starting up.
                if (!connection.datagramsAlive && connection.roundTripMillis != null && !connection.usb) {
                    Text("Real-time features need PolyDock's UDP port (47811 by default) allowed by Windows Firewall on the PC.")
                }
                Button(onClick = model::disconnect) { Text("Disconnect") }
            }

            is ConnectionState.Reconnecting -> {
                CircularProgressIndicator()
                Text("The connection to ${connection.pcName} was lost. Reconnecting over ${transport(connection.usb)}…")
                Text("Attempt ${connection.attempt} of ${connection.maxAttempts}")
                Button(onClick = model::disconnect) { Text("Stop") }
            }

            is ConnectionState.Failed -> {
                val message = UserMessages.describe(connection.error, connection.usb)
                Panel {
                    Fact(message.title, message.body)
                }
                Button(onClick = { model.show(Screen.Home) }) { Text("Back to PCs") }
            }
        }
    }
}

private fun transport(usb: Boolean) = if (usb) "USB" else "Wi-Fi"
