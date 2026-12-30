package com.polydock.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import com.polydock.app.discovery.DiscoveredPc
import com.polydock.protocol.PolyDockPorts

@Composable
fun PinPairingScreen(model: MainViewModel, pc: DiscoveredPc?) {
    var address by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf(PolyDockPorts.TCP.toString()) }
    // Deliberately not saved: a PIN does not belong in the saved instance state.
    var pin by remember { mutableStateOf("") }
    val typed = pc == null && !model.usb

    Page(title = "Pair with PIN", onBack = { model.show(Screen.Home) }) {
        Text("On the PC, open the Pairing tab in PolyDock and start pairing. The code lasts two minutes.")

        when {
            pc != null -> Fact("PC", pc.name)
            model.usb -> Fact("PC", "Connected by USB")
            else -> {
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text("PC's IP address") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = port,
                    onValueChange = { value -> port = value.filter { it in '0'..'9' }.take(5) },
                    label = { Text("Port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        OutlinedTextField(
            value = pin,
            onValueChange = { value -> pin = value.filter { it in '0'..'9' }.take(6) },
            label = { Text("6-digit PIN") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth(),
        )

        Button(
            onClick = { model.pairWithPin(pc, address, port, pin) },
            enabled = pin.length == 6 && (!typed || address.isNotBlank()) && !model.pairing,
        ) { Text("Pair") }
    }
}
