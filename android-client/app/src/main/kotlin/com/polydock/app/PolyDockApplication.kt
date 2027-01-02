package com.polydock.app

import android.app.Application
import android.content.Context
import android.util.Log
import com.polydock.app.connection.Cancellable
import com.polydock.app.connection.Connection
import com.polydock.app.connection.ConnectionManager
import com.polydock.app.connection.LiveSession
import com.polydock.app.connection.ReconnectPolicy
import com.polydock.app.connection.Scheduler
import com.polydock.app.connection.Target
import com.polydock.app.connection.targetFor
import com.polydock.app.data.AndroidClipboard
import com.polydock.app.data.DownloadsStore
import com.polydock.app.data.DeviceProfile
import com.polydock.app.data.KeystoreSecretBox
import com.polydock.app.discovery.NsdDiscovery
import com.polydock.app.ui.Permissions
import com.polydock.gamepad.GamepadModule
import com.polydock.input.InputModule
import com.polydock.module.DiagnosticModule
import com.polydock.module.ModuleHost
import com.polydock.sync.SyncModule
import com.polydock.sync.SyncState
import com.polydock.transport.HostAddresses
import com.polydock.transport.PairedHost
import com.polydock.transport.PairedHostStore
import com.polydock.transport.PhoneInfo
import com.polydock.transport.PolyDockClient
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow

/** The objects shared by the screens and the connection service. */
class PolyDockApplication : Application() {
    val phone: PhoneInfo by lazy { DeviceProfile.load(this) }
    val input = InputModule()
    val gamepad = GamepadModule()
    val clipboard: AndroidClipboard by lazy { AndroidClipboard(this) }
    val syncState = MutableStateFlow(SyncState())
    val sync: SyncModule by lazy {
        SyncModule(clipboard, DownloadsStore(this)).apply {
            autoSync = getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_CLIPBOARD, true)
            observe { syncState.value = it }
        }
    }

    override fun onCreate() {
        super.onCreate()
        clipboard.watch(::syncClipboard)
    }

    /** Sends a new local copy. Does nothing unless the app has focus, as Android requires. */
    fun syncClipboard() {
        if (sync.autoSync) clipboard.readNew()?.let(sync::onLocalClipboard)
    }

    /** Feature modules are registered here and nowhere else. */
    val modules: ModuleHost by lazy {
        ModuleHost { Log.w("PolyDock", it) }.apply {
            register(DiagnosticModule())
            register(input)
            register(gamepad)
            register(sync)
        }
    }
    val client: PolyDockClient by lazy { PolyDockClient(phone, modules) }
    val discovery: NsdDiscovery by lazy { NsdDiscovery(this) }

    val hosts: PairedHostStore by lazy {
        PairedHostStore(File(noBackupFilesDir, "paired-pcs.bin"), KeystoreSecretBox())
    }

    val connections: ConnectionManager by lazy {
        val timer = Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "polydock-reconnect").apply { isDaemon = true }
        }
        ConnectionManager(
            connector = { host, addresses, usb, listener ->
                val connected = client.connect(host, addresses, usb, listener)
                val session = object : LiveSession {
                    override fun start() = connected.session.start()

                    override fun close() = connected.session.close()
                }
                Connection(session, connected.address, connected.pcVersionName, connected.pcCodename)
            },
            executor = Executors.newCachedThreadPool(),
            onConnected = ::rememberAddress,
            policy = ReconnectPolicy(),
            scheduler = Scheduler { delayMillis, task ->
                val scheduled = timer.schedule(Runnable { task() }, delayMillis, TimeUnit.MILLISECONDS)
                Cancellable { scheduled.cancel(false) }
            },
            resolve = ::reconnectTarget,
        )
    }

    /** The same choices a tap on the PC would make now. Null stops the retries. */
    private fun reconnectTarget(last: Target): Target? {
        val stored = hosts.find(last.host.serverId) ?: return null
        val usb = getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getBoolean(KEY_USB, false)
        if (!usb && !Permissions.localNetworkGranted(this)) return null
        return targetFor(stored, discovery.found.value.firstOrNull { it.serverId == stored.serverId }, usb)
    }

    private fun rememberAddress(used: PairedHost, address: String) {
        if (address == HostAddresses.LOOPBACK) return
        // Update what is stored now: the PC may have been forgotten or paired again.
        val stored = hosts.find(used.serverId) ?: return
        val addresses = (listOf(address) + stored.addresses).distinct().take(4)
        hosts.save(stored.copy(addresses = addresses, port = used.port, udpPort = used.udpPort))
    }

    companion object {
        const val PREFERENCES = "polydock"
        const val KEY_USB = "usb"
        const val KEY_AUTO_CLIPBOARD = "autoClipboard"
    }
}
