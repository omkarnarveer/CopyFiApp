package com.example.copyfi.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.Inet4Address
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android NSD (_copyfi._tcp.) registration & discovery helper.
 * Serializes resolveService() calls so simultaneous peers are not dropped with FAILURE_ALREADY_ACTIVE.
 */
class MdnsHelper(
    context: Context,
    private val onResolvedPeer: (host: String, port: Int) -> Unit,
) {
    companion object {
        const val SERVICE_TYPE = "_copyfi._tcp."
    }

    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val resolveQueue = ConcurrentLinkedQueue<NsdServiceInfo>()
    private val resolving = AtomicBoolean(false)

    @Volatile
    private var active = false

    @Volatile
    var isRegistered: Boolean = false
        private set

    fun start(serviceName: String, port: Int) {
        stop()
        val mgr = nsdManager ?: return
        active = true
        try {
            val info = NsdServiceInfo().apply {
                this.serviceName = serviceName.take(48).ifBlank { "CopyFi-Android" }
                this.serviceType = SERVICE_TYPE
                this.port = port
            }
            val reg = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                    isRegistered = true
                }

                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    isRegistered = false
                }

                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                    isRegistered = false
                }

                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    isRegistered = false
                }
            }
            registrationListener = reg
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, reg)
        } catch (_: Exception) {
        }

        try {
            val disc = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (!active || !serviceInfo.serviceType.contains("_copyfi")) return
                    resolveQueue.offer(serviceInfo)
                    drainResolveQueue(mgr)
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }
            discoveryListener = disc
            mgr.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, disc)
        } catch (_: Exception) {
        }
    }

    private fun drainResolveQueue(mgr: NsdManager) {
        if (!active || !resolving.compareAndSet(false, true)) return
        val next = resolveQueue.poll()
        if (next == null) {
            resolving.set(false)
            return
        }
        try {
            @Suppress("DEPRECATION")
            mgr.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) {
                    resolving.set(false)
                    drainResolveQueue(mgr)
                }

                override fun onServiceResolved(si: NsdServiceInfo) {
                    try {
                        @Suppress("DEPRECATION")
                        val host = (si.host as? Inet4Address)?.hostAddress ?: si.host?.hostAddress
                        if (!host.isNullOrBlank() && !host.startsWith("127.") && si.port > 0) {
                            onResolvedPeer(host, si.port)
                        }
                    } finally {
                        resolving.set(false)
                        drainResolveQueue(mgr)
                    }
                }
            })
        } catch (_: Exception) {
            resolving.set(false)
            drainResolveQueue(mgr)
        }
    }

    fun stop() {
        active = false
        resolveQueue.clear()
        resolving.set(false)
        val mgr = nsdManager ?: return
        registrationListener?.let {
            try {
                mgr.unregisterService(it)
            } catch (_: Exception) {
            }
        }
        registrationListener = null
        discoveryListener?.let {
            try {
                mgr.stopServiceDiscovery(it)
            } catch (_: Exception) {
            }
        }
        discoveryListener = null
        isRegistered = false
    }
}
