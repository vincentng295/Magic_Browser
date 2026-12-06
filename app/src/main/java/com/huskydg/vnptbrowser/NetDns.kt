package com.huskydg.vnptbrowser

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import engine.Engine

/**
 * Tells the engine which DNS servers the device's real (non-VPN) network uses, so a domain in "Forced IP"
 * can be resolved by the engine itself with UDP/53 queries (no system resolver / netd involved).
 */
object NetDns {
    fun init(ctx: Context) {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return
        refresh(cm)
        try {
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
            cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = refresh(cm)
                override fun onLinkPropertiesChanged(network: Network, lp: android.net.LinkProperties) = refresh(cm)
                override fun onLost(network: Network) = refresh(cm)
            })
        } catch (_: Exception) {}
    }

    @Suppress("DEPRECATION")
    private fun refresh(cm: ConnectivityManager) {
        try {
            fun real(n: Network) = cm.getNetworkCapabilities(n)?.let {
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            } == true
            val nets = cm.allNetworks.filter { real(it) }
            val best = cm.activeNetwork?.takeIf { real(it) }
                ?: nets.firstOrNull { cm.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true }
                ?: nets.firstOrNull()
            val dns = best?.let { cm.getLinkProperties(it) }?.dnsServers.orEmpty()
                .filter { !it.isLinkLocalAddress }.mapNotNull { it.hostAddress }.joinToString(",")
            Engine.setSystemDNS(dns)
        } catch (_: Throwable) {}
    }
}
