package com.polydock.app.ui

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.polydock.app.PolyDockApplication
import com.polydock.app.connection.ConnectionService
import com.polydock.app.connection.ConnectionState
import com.polydock.app.connection.targetFor
import com.polydock.app.data.outgoingFile
import com.polydock.app.discovery.DiscoveredPc
import com.polydock.protocol.PairingUri
import com.polydock.protocol.PolyDockPorts
import com.polydock.transport.HostAddresses
import com.polydock.transport.PairedHost
import com.polydock.transport.VersionMismatchException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Home : Screen

    /** [pc] is null when the address is typed in, or over USB. */
    data class PinEntry(val pc: DiscoveredPc?) : Screen

    data object Scanner : Screen

    data object Status : Screen

    data object About : Screen

    /** Screens reached from the connection screen. */
    sealed interface Control : Screen

    data object Touchpad : Control

    data object Keyboard : Control

    data object Presenter : Control

    data object Gamepad : Control

    data object Sync : Control
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as PolyDockApplication
    private val preferences = app.getSharedPreferences(PolyDockApplication.PREFERENCES, Context.MODE_PRIVATE)

    val connection = app.connections.state
    val discovered = app.discovery.found
    val discoveryFailed = app.discovery.failed
    val phone get() = app.phone
    val input = app.input
    val gamepad = app.gamepad
    val sync get() = app.sync
    val syncState = app.syncState

    var autoClipboard by mutableStateOf(preferences.getBoolean(PolyDockApplication.KEY_AUTO_CLIPBOARD, true))
        private set

    fun changeAutoClipboard(value: Boolean) {
        autoClipboard = value
        preferences.edit().putBoolean(PolyDockApplication.KEY_AUTO_CLIPBOARD, value).apply()
        app.sync.autoSync = value
    }

    /** The button: sends what is on the clipboard now, even if it was synced before. */
    fun sendClipboard() {
        val text = app.clipboard.read()
        if (text.isNullOrEmpty()) {
            message = UserMessage("Nothing to send", "The phone's clipboard holds no text.")
        } else {
            app.sync.onLocalClipboard(text, manual = true)
        }
    }

    fun sendFiles(uris: List<android.net.Uri>) = app.sync.sendFiles(uris.map { outgoingFile(app, it) })

    var sensitivity by mutableStateOf(preferences.getFloat(KEY_SENSITIVITY, 1f))
        private set

    // Off in the emulator: there an injected click can land back on the pad and repeat forever.
    var tapToClick by mutableStateOf(preferences.getBoolean(KEY_TAP_TO_CLICK, Build.HARDWARE != "ranchu"))
        private set

    var screen by mutableStateOf<Screen>(Screen.Home)
        private set
    var usb by mutableStateOf(preferences.getBoolean(PolyDockApplication.KEY_USB, false))
        private set
    var hosts by mutableStateOf(emptyList<PairedHost>())
        private set
    var message by mutableStateOf<UserMessage?>(null)
        private set
    var pairing by mutableStateOf(false)
        private set
    var localNetworkGranted by mutableStateOf(Permissions.localNetworkGranted(application))
        private set

    init {
        viewModelScope.launch { hosts = withContext(Dispatchers.IO) { app.hosts.list() } }
        viewModelScope.launch {
            connection.collect { state ->
                if (state is ConnectionState.Failed) message = UserMessages.describe(state.error, state.usb)
            }
        }
    }

    fun show(next: Screen) {
        screen = next
    }

    fun back() {
        screen = if (screen is Screen.Control) Screen.Status else Screen.Home
    }

    fun changeSensitivity(value: Float) {
        sensitivity = value
        preferences.edit().putFloat(KEY_SENSITIVITY, value).apply()
    }

    fun changeTapToClick(value: Boolean) {
        tapToClick = value
        preferences.edit().putBoolean(KEY_TAP_TO_CLICK, value).apply()
    }

    fun dismissMessage() {
        message = null
    }

    fun refreshPermissions() {
        localNetworkGranted = Permissions.localNetworkGranted(app)
    }

    fun selectUsb(selected: Boolean) {
        usb = selected
        preferences.edit().putBoolean(PolyDockApplication.KEY_USB, selected).apply()
        app.connections.transportChanged()
    }

    fun startDiscovery() = app.discovery.start()

    fun stopDiscovery() = app.discovery.stop()

    fun connect(host: PairedHost) {
        if (!usb && !localNetworkGranted) {
            message = NEEDS_LOCAL_NETWORK
            return
        }
        val seen = discovered.value.firstOrNull { it.serverId == host.serverId }
        val target = targetFor(host, seen, usb)
        if (target == null) {
            message = UserMessage(
                "${host.name} isn't on this network",
                "Check that it is switched on, running PolyDock and on the same Wi-Fi. You can also use USB.",
            )
            return
        }
        app.connections.connect(target.host, target.addresses, usb)
        ConnectionService.start(app)
        screen = Screen.Status
    }

    fun disconnect() = app.connections.disconnect()

    fun forget(host: PairedHost) {
        val active = connection.value
        if (active is ConnectionState.Connecting ||
            (active is ConnectionState.Connected && active.serverId == host.serverId) ||
            (active is ConnectionState.Reconnecting && active.serverId == host.serverId)
        ) {
            app.connections.disconnect()
        }
        viewModelScope.launch {
            hosts = withContext(Dispatchers.IO) {
                app.hosts.remove(host.serverId)
                app.hosts.list()
            }
        }
    }

    fun pairWithPin(pc: DiscoveredPc?, typedAddress: String, typedPort: String, pin: String) {
        val advertised = pc?.protocolVersion
        if (advertised != null && advertised != phone.protocolVersion) {
            showMismatch(pc)
            return
        }
        if (!usb && !localNetworkGranted) {
            message = NEEDS_LOCAL_NETWORK
            return
        }
        val addresses = HostAddresses.candidates(usb, pc?.addresses ?: listOf(typedAddress.trim()), emptyList())
        val port = pc?.port ?: typedPort.toIntOrNull()?.takeIf { it in 1..65535 }
        if (addresses.isEmpty() || port == null) {
            message = UserMessage(
                "Check the address",
                "Enter the PC's local IP address, for example 192.168.1.20, and port ${PolyDockPorts.TCP}.",
            )
            return
        }
        val udpPort = pc?.udpPort ?: PolyDockPorts.UDP
        pair { app.client.pairWithPin(addresses, port, pin, pc?.name ?: "PC at ${addresses.first()}", udpPort) }
    }

    /** False if the code is not a PolyDock pairing code, so scanning should go on. */
    fun onQrScanned(text: String): Boolean {
        if (screen != Screen.Scanner || pairing) return true
        val uri = PairingUri.parse(text) ?: return false
        screen = Screen.Home
        if (!usb && !localNetworkGranted) {
            message = NEEDS_LOCAL_NETWORK
            return true
        }
        val seen = discovered.value.firstOrNull { it.serverId == uri.serverId }
        val addresses = HostAddresses.candidates(usb, seen?.addresses.orEmpty(), uri.addresses)
        val udpPort = seen?.udpPort ?: PolyDockPorts.UDP
        pair { app.client.pairWithQr(uri, addresses, seen?.name ?: "PolyDock PC", udpPort) }
        return true
    }

    fun showMismatch(pc: DiscoveredPc) {
        val mismatch = VersionMismatchException(
            phone.versionName, phone.protocolVersion, pc.versionName, pc.protocolVersion ?: 0,
        )
        message = UserMessages.describe(mismatch, usb)
    }

    private fun pair(handshake: () -> PairedHost) {
        if (pairing) return
        pairing = true
        viewModelScope.launch {
            try {
                val host = withContext(Dispatchers.IO) {
                    val paired = handshake()
                    // Prefer the PC's advertised name over a placeholder.
                    val name = discovered.value.firstOrNull { it.serverId == paired.serverId }?.name
                    val named = if (name == null) paired else paired.copy(name = name)
                    app.hosts.save(named)
                    named
                }
                hosts = withContext(Dispatchers.IO) { app.hosts.list() }
                screen = Screen.Home
                connect(host)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                message = UserMessages.describe(failure, usb)
            } finally {
                pairing = false
            }
        }
    }

    private companion object {
        const val KEY_SENSITIVITY = "touchpadSensitivity"
        const val KEY_TAP_TO_CLICK = "tapToClick"

        val NEEDS_LOCAL_NETWORK = UserMessage(
            "Local network access is off",
            "Android needs your permission before PolyDock can reach a PC over Wi-Fi. " +
                "Allow it on the home screen, or use USB.",
        )
    }
}
