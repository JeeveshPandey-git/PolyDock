package com.polydock.app.ui

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.polydock.app.ui.gamepad.GamepadScreen
import com.polydock.app.ui.input.KeyboardScreen
import com.polydock.app.ui.input.PresenterScreen
import com.polydock.app.ui.input.TouchpadScreen
import com.polydock.app.ui.sync.IncomingFileDialog
import com.polydock.app.ui.sync.SyncScreen

/** The screens, the dialogs and the things that follow the app's visibility. */
@Composable
fun PolyDockApp(model: MainViewModel = viewModel()) {
    val context = LocalContext.current
    val connection by model.connection.collectAsStateWithLifecycle()

    // The user may have changed a permission in system settings.
    LifecycleResumeEffect(Unit) {
        model.refreshPermissions()
        onPauseOrDispose {}
    }

    // Discovery runs only while the app is visible and using Wi-Fi.
    val discover = !model.usb && model.localNetworkGranted
    LifecycleStartEffect(discover) {
        if (discover) model.startDiscovery()
        onStopOrDispose { model.stopDiscovery() }
    }

    // The connection works without it; only its notification would be hidden.
    val askForNotifications =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    BackHandler(enabled = model.screen != Screen.Home) { model.back() }

    Surface(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
            when (val screen = model.screen) {
                Screen.Home -> HomeScreen(
                    model = model,
                    connection = connection,
                    onConnect = { host ->
                        if (Permissions.shouldAskForNotifications(context)) {
                            askForNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        model.connect(host)
                    },
                )

                is Screen.PinEntry -> PinPairingScreen(model, screen.pc)
                Screen.Scanner -> QrScannerScreen(onText = model::onQrScanned, onBack = { model.show(Screen.Home) })
                Screen.Status -> StatusScreen(model, connection)
                Screen.About -> AboutScreen(model.phone.deviceName, onBack = { model.show(Screen.Home) })
                Screen.Touchpad -> TouchpadScreen(model)
                Screen.Keyboard -> KeyboardScreen(model)
                Screen.Presenter -> PresenterScreen(model)
                Screen.Gamepad -> GamepadScreen(model)
                Screen.Sync -> SyncScreen(model)
            }
        }
    }

    if (model.pairing) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Pairing…") },
            text = { CircularProgressIndicator() },
            confirmButton = {},
        )
    }

    IncomingFileDialog(model)

    model.message?.let { message ->
        AlertDialog(
            onDismissRequest = model::dismissMessage,
            title = { Text(message.title) },
            text = { Text(message.body) },
            confirmButton = { TextButton(onClick = model::dismissMessage) { Text("OK") } },
        )
    }
}
