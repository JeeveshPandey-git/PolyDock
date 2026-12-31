package com.polydock.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.polydock.app.connection.ConnectionState
import com.polydock.transport.PairedHost

/** Discovery, the paired PCs and the ways to add one. */
@Composable
fun HomeScreen(model: MainViewModel, connection: ConnectionState, onConnect: (PairedHost) -> Unit) {
    val discovered by model.discovered.collectAsStateWithLifecycle()
    val discoveryFailed by model.discoveryFailed.collectAsStateWithLifecycle()
    var forgetting by remember { mutableStateOf<PairedHost?>(null) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("PolyDock", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { model.show(Screen.About) }) { Text("About") }
        }

        val active = when (connection) {
            is ConnectionState.Connecting -> "Connecting to ${connection.pcName}…"
            is ConnectionState.Connected -> "Connected to ${connection.pcName}"
            is ConnectionState.Reconnecting -> "Reconnecting to ${connection.pcName}…"
            else -> null
        }
        if (active != null) {
            Panel {
                Text(active, style = MaterialTheme.typography.titleMedium)
                Button(onClick = { model.show(Screen.Status) }) { Text("View connection") }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !model.usb, onClick = { model.selectUsb(false) }, label = { Text("Wi-Fi") })
            FilterChip(selected = model.usb, onClick = { model.selectUsb(true) }, label = { Text("USB") })
        }

        if (model.usb) {
            Text("Plug in the cable, allow USB debugging, and turn on USB mode in PolyDock on the PC.")
        } else if (!model.localNetworkGranted) {
            LocalNetworkPanel(model)
        }

        Text("Paired PCs", style = MaterialTheme.typography.titleMedium)
        if (model.hosts.isEmpty()) Text("None yet.")
        model.hosts.forEach { host ->
            Panel {
                Text(host.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    when {
                        model.usb -> "Over USB"
                        discovered.any { it.serverId == host.serverId } -> "On this network"
                        else -> "Not seen on this network"
                    },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onConnect(host) }) { Text("Connect") }
                    TextButton(onClick = { forgetting = host }) { Text("Forget") }
                }
            }
        }

        if (!model.usb && model.localNetworkGranted) {
            Text("Found on this network", style = MaterialTheme.typography.titleMedium)
            val unpaired = discovered.filter { pc -> model.hosts.none { it.serverId == pc.serverId } }
            when {
                discoveryFailed -> Text("Discovery isn't working. Pair with a PIN and type the PC's address.")
                unpaired.isEmpty() -> Text("Looking for PCs…")
            }
            unpaired.forEach { pc ->
                val outdated = pc.protocolVersion != null && pc.protocolVersion != model.phone.protocolVersion
                Panel {
                    Text(pc.name, style = MaterialTheme.typography.titleMedium)
                    Text(if (outdated) "Needs an update before it can pair" else "PolyDock ${pc.versionName}")
                    Button(
                        onClick = { if (outdated) model.showMismatch(pc) else model.show(Screen.PinEntry(pc)) },
                    ) { Text("Pair") }
                }
            }
        }

        Text("Pair a new PC", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { model.show(Screen.Scanner) }) { Text("Scan QR code") }
            OutlinedButton(onClick = { model.show(Screen.PinEntry(null)) }) { Text("Enter PIN") }
        }
    }

    forgetting?.let { host ->
        AlertDialog(
            onDismissRequest = { forgetting = null },
            title = { Text("Forget ${host.name}?") },
            text = { Text("You will need to pair again. Also remove this phone on the PC.") },
            confirmButton = {
                TextButton(onClick = { model.forget(host); forgetting = null }) { Text("Forget") }
            },
            dismissButton = { TextButton(onClick = { forgetting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun LocalNetworkPanel(model: MainViewModel) {
    val context = LocalContext.current
    // After a refusal Android may not show the prompt again, so offer the settings page.
    var refused by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        refused = !granted
        model.refreshPermissions()
    }

    Panel {
        Text("Allow local network access", style = MaterialTheme.typography.titleMedium)
        Text("PolyDock needs it to find and connect to your PC over Wi-Fi. USB works without it.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { request.launch(Permissions.LOCAL_NETWORK) }) { Text("Allow") }
            if (refused) {
                TextButton(onClick = { context.startActivity(Permissions.appSettings(context)) }) {
                    Text("App settings")
                }
            }
        }
    }
}
