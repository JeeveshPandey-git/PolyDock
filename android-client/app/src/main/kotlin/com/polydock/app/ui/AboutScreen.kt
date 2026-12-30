package com.polydock.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.polydock.app.AppVersion

@Composable
fun AboutScreen(deviceName: String, onBack: () -> Unit) {
    Page(title = "About", onBack = onBack) {
        Text(AppVersion.displayString, style = MaterialTheme.typography.titleMedium)
        Panel {
            Fact("Version", AppVersion.versionName)
            Fact("Codename", AppVersion.codename)
            Fact("Protocol version", AppVersion.protocolVersion.toString())
            Fact("This phone's name", deviceName)
        }
    }
}
