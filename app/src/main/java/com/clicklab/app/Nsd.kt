package com.clicklab.app

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.LinkedList

/**
 * Kablosuz hata ayıklamanın mDNS hizmetini bulur ("_adb-tls-pairing._tcp" = eşleme penceresi,
 * "_adb-tls-connect._tcp" = bağlantı). Yalnızca bu telefona ait olan kayıtları kabul eder;
 * ağdaki başka telefonların kayıtları yok sayılır.
 */
class NsdFinder(
    ctx: Context,
    private val type: String,
    private val onFound: (String, Int) -> Unit,
    private val onLost: () -> Unit = {}
) {
    private val nsd = ctx.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val handler = Handler(Looper.getMainLooper())
    private val pending = LinkedList<NsdServiceInfo>()
    private var resolving = false
    @Volatile private var started = false

    private val disc = object : NsdManager.DiscoveryListener {
        override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
        override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
        override fun onDiscoveryStarted(serviceType: String?) {}
        override fun onDiscoveryStopped(serviceType: String?) {}
        override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
            if (serviceInfo == null) return
            synchronized(this@NsdFinder) { pending.add(serviceInfo) }
            next()
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo?) {
            onLost()
        }
    }

    fun start() {
        if (started) return
        started = true
        try {
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, disc)
        } catch (e: Exception) {
            started = false
        }
    }

    fun stop() {
        if (!started) return
        started = false
        try {
            nsd.stopServiceDiscovery(disc)
        } catch (e: Exception) { }
        synchronized(this) { pending.clear(); resolving = false }
    }

    private fun next() {
        var picked: NsdServiceInfo? = null
        synchronized(this) {
            if (!resolving && pending.isNotEmpty() && started) {
                resolving = true
                picked = pending.removeFirst()
            }
        }
        val s: NsdServiceInfo = picked ?: return
        try {
            @Suppress("DEPRECATION")
            nsd.resolveService(s, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                    synchronized(this@NsdFinder) {
                        resolving = false
                        // 3 = FAILURE_ALREADY_ACTIVE: biraz sonra tekrar dene.
                        if (errorCode == 3 && started) pending.addLast(s)
                    }
                    handler.postDelayed({ next() }, 300)
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo?) {
                    synchronized(this@NsdFinder) { resolving = false }
                    @Suppress("DEPRECATION")
                    val h: InetAddress? = serviceInfo?.host
                    if (serviceInfo != null && h != null && isLocal(h)) {
                        onFound(h.hostAddress ?: "127.0.0.1", serviceInfo.port)
                    }
                    handler.post { next() }
                }
            })
        } catch (e: Exception) {
            synchronized(this) { resolving = false }
        }
    }

    private fun isLocal(a: InetAddress): Boolean {
        if (a.isLoopbackAddress || a.isAnyLocalAddress) return true
        val want = (a.hostAddress ?: return false).substringBefore('%')
        return try {
            val en = NetworkInterface.getNetworkInterfaces()
            var ok = false
            while (en != null && en.hasMoreElements() && !ok) {
                val ips = en.nextElement().inetAddresses
                while (ips.hasMoreElements()) {
                    if ((ips.nextElement().hostAddress ?: "").substringBefore('%') == want) { ok = true; break }
                }
            }
            ok
        } catch (e: Exception) {
            false
        }
    }
}
