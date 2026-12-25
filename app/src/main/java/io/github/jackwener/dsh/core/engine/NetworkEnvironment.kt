package io.github.jackwener.dsh.core.engine

import android.content.Context
import android.net.*
import android.os.SystemClock

internal object NetworkEnvironment {
    data class Snapshot(val mode:String, val proxy:EngineProxy.Proxy?)
    private var cached:Snapshot?=null
    private var until=0L
    private var watching=false
    private val callback=object:ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network:Network) = invalidate()
        override fun onLost(network:Network) = invalidate()
        override fun onLinkPropertiesChanged(network:Network, linkProperties:LinkProperties) = invalidate()
        override fun onCapabilitiesChanged(network:Network, networkCapabilities:NetworkCapabilities) = invalidate()
    }
    @Synchronized private fun invalidate() { cached=null }
    @Synchronized fun current(context:Context):Snapshot {
        val now=SystemClock.elapsedRealtime()
        cached?.takeIf { now<until }?.let { return it }
        val cm=context.applicationContext.getSystemService(ConnectivityManager::class.java)
        if (!watching && cm!=null) watching=runCatching { cm.registerDefaultNetworkCallback(callback);true }.getOrDefault(false)
        val result=runCatching {
            val info=cm?.defaultProxy
            if(info?.pacFileUrl?.let { it!=Uri.EMPTY }==true) return@runCatching Snapshot("pac",null)
            val host=info?.host ?: System.getProperty("https.proxyHost")?.takeIf { it.isNotBlank() } ?: System.getProperty("http.proxyHost")
            val port=info?.port ?: (System.getProperty("https.proxyPort") ?: System.getProperty("http.proxyPort"))?.toIntOrNull() ?: 80
            val exclusions=info?.exclusionList?.toList() ?: EngineProxy.parseNonProxyHosts(System.getProperty("http.nonProxyHosts"))
            when {
                !host.isNullOrBlank() && port in 1..65535 -> Snapshot("proxy",EngineProxy.Proxy(host,port,exclusions))
                cm?.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true -> Snapshot("vpn",null)
                else -> Snapshot("direct",null)
            }
        }.getOrElse { Snapshot("unknown",null) }
        until=now+if(watching) 60000L else 5000L
        cached=result
        return result
    }
}
