package io.github.jackwener.dsh.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import io.github.jackwener.dsh.core.engine.EngineRuntimeEnv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import kotlin.coroutines.resume

internal object NetworkDiagnosis {
    const val ENDPOINT = "https://example.com/"
    private const val SOCKET_TIMEOUT_MS = 5_000
    private const val CHECK_TIMEOUT_MS = 12_000L

    enum class Vpn { Active, NotDetected, Unknown }
    enum class ProxyConfig { Manual, Pac, Absent, Unknown }
    enum class Presence { Present, Absent, Unknown }
    enum class Mode { Inherit, NoAppProxy, RequireAppProxy }
    enum class Route { ExplicitProxy, NoExplicitProxy, Unknown }
    enum class Error { Timeout, Dns, Tls, Connection, Unavailable, ProxyUnavailable, Other }

    data class Snapshot(
        val vpn: Vpn,
        val systemProxy: ProxyConfig,
        val appProcessProxy: Presence,
        val linuxProxy: Presence,
    )

    data class Result(val route: Route = Route.Unknown, val status: Int? = null, val error: Error? = null)

    fun snapshot(context: Context): Snapshot {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val vpn = runCatching {
            val capabilities = manager?.let { cm -> cm.activeNetwork?.let(cm::getNetworkCapabilities) }
            when {
                capabilities == null -> Vpn.Unknown
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> Vpn.Active
                else -> Vpn.NotDetected
            }
        }.getOrDefault(Vpn.Unknown)
        val systemProxy = runCatching {
            val info = manager?.defaultProxy
            when {
                manager == null -> ProxyConfig.Unknown
                info?.pacFileUrl?.let { it != Uri.EMPTY } == true -> ProxyConfig.Pac
                !info?.host.isNullOrBlank() && (info?.port ?: 0) > 0 -> ProxyConfig.Manual
                else -> ProxyConfig.Absent
            }
        }.getOrDefault(ProxyConfig.Unknown)
        val processProxy = runCatching {
            if (listOf("https.proxyHost", "http.proxyHost", "socksProxyHost").any { !System.getProperty(it).isNullOrBlank() }) {
                Presence.Present
            } else Presence.Absent
        }.getOrDefault(Presence.Unknown)
        val linuxProxy = when {
            systemProxy == ProxyConfig.Unknown || processProxy == Presence.Unknown -> Presence.Unknown
            EngineRuntimeEnv.systemProxy(context) != null -> Presence.Present
            else -> Presence.Absent
        }
        return Snapshot(vpn, systemProxy, processProxy, linuxProxy)
    }

    // Keep a UI deadline even when the platform's DNS lookup outlives the socket timeouts.
    suspend fun checkAndroid(context: Context, mode: Mode): Result = withTimeoutOrNull(CHECK_TIMEOUT_MS) {
        suspendCancellableCoroutine { continuation ->
            Dispatchers.IO.dispatch(continuation.context, Runnable {
                if (continuation.isActive) continuation.resume(request(context, mode))
            })
        }
    } ?: Result(error = Error.Timeout)

    private fun configuredAndroidProxy(context: Context): Proxy? = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val info = manager.defaultProxy
        if (info?.pacFileUrl?.let { it != Uri.EMPTY } == true) return null
        val host = if (info != null) info.host else System.getProperty("https.proxyHost")
        val port = if (info != null) info.port else System.getProperty("https.proxyPort")?.toIntOrNull() ?: 443
        if (host.isNullOrBlank() || port !in 1..65535) return null
        Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port))
    }.getOrNull()

    private fun request(context: Context, mode: Mode): Result {
        var connection: HttpsURLConnection? = null
        return try {
            val endpoint = URL(ENDPOINT)
            val client = when (mode) {
                Mode.Inherit -> endpoint.openConnection()
                Mode.NoAppProxy -> endpoint.openConnection(Proxy.NO_PROXY)
                Mode.RequireAppProxy -> {
                    val proxy = configuredAndroidProxy(context) ?: return Result(error = Error.ProxyUnavailable)
                    endpoint.openConnection(proxy)
                }
            } as HttpsURLConnection
            connection = client
            client.requestMethod = "HEAD"
            client.connectTimeout = SOCKET_TIMEOUT_MS
            client.readTimeout = SOCKET_TIMEOUT_MS
            client.instanceFollowRedirects = false
            client.useCaches = false
            val status = client.responseCode
            if (status !in 100..599) Result(error = Error.Connection)
            else Result(if (client.usingProxy()) Route.ExplicitProxy else Route.NoExplicitProxy, status)
        } catch (_: SocketTimeoutException) {
            Result(error = Error.Timeout)
        } catch (_: UnknownHostException) {
            Result(error = Error.Dns)
        } catch (_: SSLException) {
            Result(error = Error.Tls)
        } catch (_: ConnectException) {
            Result(error = Error.Connection)
        } catch (_: NoRouteToHostException) {
            Result(error = Error.Connection)
        } catch (_: SecurityException) {
            Result(error = Error.Unavailable)
        } catch (_: IOException) {
            Result(error = Error.Other)
        } catch (_: RuntimeException) {
            Result(error = Error.Other)
        } finally {
            runCatching { connection?.disconnect() }
        }
    }
}
