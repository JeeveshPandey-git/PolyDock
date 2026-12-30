package com.polydock.app.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Finds PCs advertising `_polydock._tcp`. Call [start] and [stop] on the main thread;
 * every callback is moved there too, so no state needs locking.
 */
class NsdDiscovery(context: Context) {
    private val manager = context.getSystemService(NsdManager::class.java)
    private val main = context.mainExecutor

    private val mutableFound = MutableStateFlow<List<DiscoveredPc>>(emptyList())
    val found: StateFlow<List<DiscoveredPc>> = mutableFound.asStateFlow()

    private val mutableFailed = MutableStateFlow(false)
    val failed: StateFlow<Boolean> = mutableFailed.asStateFlow()

    private var listener: NsdManager.DiscoveryListener? = null
    private var generation = 0

    // Keyed by service name.
    private val pcs = HashMap<String, DiscoveredPc>()
    private val watches = HashMap<String, Any>() // API 34+: ServiceInfoCallback
    private val unresolved = ArrayDeque<NsdServiceInfo>() // API 29 to 33
    private var resolving = false

    fun start() {
        if (listener != null) return
        val current = ++generation
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = post(current) {
                listener = null
                mutableFailed.value = true
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) = post(current) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    watch(current, serviceInfo)
                } else {
                    unresolved.addLast(serviceInfo)
                    resolveNext(current)
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) = post(current) { lose(serviceInfo.serviceName) }
        }

        listener = discovery
        mutableFailed.value = false
        try {
            manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery)
        } catch (_: RuntimeException) { // Includes a missing permission.
            listener = null
            mutableFailed.value = true
        }
    }

    fun stop() {
        generation++
        listener?.let { runCatching { manager.stopServiceDiscovery(it) } }
        listener = null
        watches.keys.toList().forEach(::unwatch)
        unresolved.clear()
        resolving = false
        pcs.clear()
        publish()
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun watch(current: Int, serviceInfo: NsdServiceInfo) {
        val name = serviceInfo.serviceName
        if (name in watches) return
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = post(current) {
                watches.remove(name)
                Unit
            }

            override fun onServiceUpdated(serviceInfo: NsdServiceInfo) = post(current) {
                update(serviceInfo, serviceInfo.hostAddresses.mapNotNull { it.hostAddress })
            }

            override fun onServiceLost() = post(current) {
                pcs.remove(name)
                publish()
            }

            override fun onServiceInfoCallbackUnregistered() = Unit
        }
        watches[name] = callback
        runCatching { manager.registerServiceInfoCallback(serviceInfo, main, callback) }
            .onFailure { watches.remove(name) }
    }

    private fun unwatch(name: String) {
        val callback = watches.remove(name) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching { manager.unregisterServiceInfoCallback(callback as NsdManager.ServiceInfoCallback) }
        }
    }

    // Before API 34 only one resolve may run at a time.
    @Suppress("DEPRECATION")
    private fun resolveNext(current: Int) {
        if (resolving) return
        val next = unresolved.removeFirstOrNull() ?: return
        resolving = true
        manager.resolveService(
            next,
            object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = post(current) {
                    resolving = false
                    resolveNext(current)
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) = post(current) {
                    resolving = false
                    update(serviceInfo, listOfNotNull(serviceInfo.host?.hostAddress))
                    resolveNext(current)
                }
            },
        )
    }

    private fun update(serviceInfo: NsdServiceInfo, addresses: List<String>) {
        val name = serviceInfo.serviceName
        val pc = DiscoveredPc.from(name, serviceInfo.attributes, addresses, serviceInfo.port) ?: return
        pcs[name] = pc
        publish()
    }

    private fun lose(name: String) {
        unwatch(name)
        pcs.remove(name)
        publish()
    }

    private fun publish() {
        mutableFound.value = pcs.values.distinctBy { it.serverId }.sortedBy { it.name }
    }

    private fun post(current: Int, action: () -> Unit) {
        main.execute { if (current == generation) action() }
    }

    private companion object {
        const val SERVICE_TYPE = "_polydock._tcp"
    }
}
