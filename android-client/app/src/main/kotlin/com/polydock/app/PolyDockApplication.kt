package com.polydock.app

import android.app.Application
import com.polydock.app.connection.Connection
import com.polydock.app.connection.ConnectionManager
import com.polydock.app.connection.LiveSession
import com.polydock.app.data.DeviceProfile
import com.polydock.app.data.KeystoreSecretBox
import com.polydock.app.discovery.NsdDiscovery
import com.polydock.transport.HostAddresses
import com.polydock.transport.PairedHost
import com.polydock.transport.PairedHostStore
import com.polydock.transport.PhoneInfo
import com.polydock.transport.PolyDockClient
import java.io.File
import java.util.concurrent.Executors

/** The objects shared by the screens and the connection service. */
class PolyDockApplication : Application() {
    val phone: PhoneInfo by lazy { DeviceProfile.load(this) }
    val client: PolyDockClient by lazy { PolyDockClient(phone) }
    val discovery: NsdDiscovery by lazy { NsdDiscovery(this) }

    val hosts: PairedHostStore by lazy {
        PairedHostStore(File(noBackupFilesDir, "paired-pcs.bin"), KeystoreSecretBox())
    }

    val connections: ConnectionManager by lazy {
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
        )
    }

    private fun rememberAddress(used: PairedHost, address: String) {
        if (address == HostAddresses.LOOPBACK) return
        // Update what is stored now: the PC may have been forgotten or paired again.
        val stored = hosts.find(used.serverId) ?: return
        hosts.save(stored.copy(addresses = (listOf(address) + stored.addresses).distinct().take(4), port = used.port))
    }
}
