package com.sipclient.amrsip.tailscale

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.sipclient.amrsip.sip.SipNative
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import tsbridge.BridgeListener
import tsbridge.Tsbridge
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress

data class TailscalePeer(
    val hostname: String,
    val ip: String,
    val online: Boolean
)

data class TailscaleUiState(
    val backendState: String = "Stopped",
    val ip: String = "",
    val authUrl: String = "",
    val peers: List<TailscalePeer> = emptyList(),
    val relayPort: Int = 0
) {
    val isConnected: Boolean get() = backendState == "Running" && ip.isNotEmpty()
}

object TailscaleManager {
    private val _state = MutableStateFlow(TailscaleUiState())
    val state: StateFlow<TailscaleUiState> = _state.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val listener = object : BridgeListener {
        override fun onStateChanged(state: String, tailscaleIP: String, peersJSON: String) {
            val peers = parsePeers(peersJSON)
            _state.update { prev ->
                prev.copy(
                    backendState = state,
                    ip = tailscaleIP,
                    peers = peers,
                    authUrl = if (state == "Running") "" else prev.authUrl
                )
            }
        }

        override fun onAuthURL(url: String) {
            _state.update { it.copy(authUrl = url) }
            SipNative.appendLog("[tsnet] Login required: $url")
        }

        override fun onLog(message: String) {
            SipNative.appendLog(message)
        }
    }

    fun start(context: Context, hostname: String, authKey: String) {
        val ctx = context.applicationContext
        appContext = ctx
        val stateDir = File(ctx.filesDir, "tailscale").apply { mkdirs() }.absolutePath
        try {
            pushAndroidInterfaces(ctx)
            registerNetworkCallback(ctx)
            _state.update { it.copy(backendState = "Starting", authUrl = "") }
            Tsbridge.start(stateDir, hostname.ifBlank { "amr-sip-android" }, authKey.trim(), listener)
        } catch (e: Exception) {
            unregisterNetworkCallback()
            _state.update { it.copy(backendState = "Error") }
            SipNative.appendLog("[tsnet] Start error: ${e.message}")
        }
    }

    private fun registerNetworkCallback(context: Context) {
        unregisterNetworkCallback()
        try {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    appContext?.let { pushAndroidInterfaces(it) }
                }

                override fun onLost(network: Network) {
                    appContext?.let { pushAndroidInterfaces(it) }
                }

                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    appContext?.let { pushAndroidInterfaces(it) }
                }
            }
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(req, cb)
            networkCallback = cb
        } catch (_: Throwable) {
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        try {
            val cm = appContext?.getSystemService(ConnectivityManager::class.java) ?: return
            cm.unregisterNetworkCallback(cb)
        } catch (_: Throwable) {
        }
    }

    @Suppress("DEPRECATION")
    private fun pushAndroidInterfaces(context: Context) {
        try {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
            val arr = JSONArray()
            var idx = 1
            // Loopback
            arr.put(
                JSONObject().apply {
                    put("name", "lo")
                    put("index", idx++)
                    put("mtu", 65536)
                    put("up", true)
                    put("loopback", true)
                    put("addrs", JSONArray().apply { put("127.0.0.1/8") })
                }
            )
            cm.allNetworks.forEach { net ->
                val caps = cm.getNetworkCapabilities(net)
                val lp = cm.getLinkProperties(net)
                if (caps != null && lp != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    val addrs = JSONArray()
                    lp.linkAddresses.forEach { la ->
                        val host = la.address?.hostAddress ?: return@forEach
                        addrs.put("$host/${la.prefixLength}")
                    }
                    if (addrs.length() > 0) {
                        arr.put(
                            JSONObject().apply {
                                put("name", lp.interfaceName ?: "wlan0")
                                put("index", idx++)
                                put("mtu", if (lp.mtu > 0) lp.mtu else 1500)
                                put("up", true)
                                put("loopback", false)
                                put("addrs", addrs)
                            }
                        )
                    }
                }
            }
            Tsbridge.setInterfacesJSON(arr.toString())
        } catch (_: Throwable) {
        }
    }

    fun stop() {
        unregisterNetworkCallback()
        try {
            Tsbridge.stop()
        } catch (_: Exception) {
        }
        _state.value = TailscaleUiState()
    }

    fun resetDevice(context: Context) {
        stop()
        val stateDir = File(context.filesDir, "tailscale")
        if (stateDir.exists()) {
            stateDir.deleteRecursively()
        }
        SipNative.appendLog("[tsnet] Device state cleared")
    }

    fun startSipRelay(remoteHost: String, remotePort: Int, localPjsipPort: Int = 15061): Int {
        return try {
            // Pre-resolve hostname using Android's OS DNS resolver (pure-Go lacks /etc/resolv.conf).
            tryResolveWithAndroidDns(remoteHost)?.let { ip ->
                Tsbridge.setResolvedHost(remoteHost, ip)
            }
            val port = Tsbridge.startSipRelay(remoteHost, remotePort.toLong(), localPjsipPort.toLong()).toInt()
            _state.update { it.copy(relayPort = port) }
            port
        } catch (e: Exception) {
            SipNative.appendLog("[tsnet] Relay error: ${e.message}")
            0
        }
    }

    private fun tryResolveWithAndroidDns(host: String): String? {
        val h = host.trim()
        if (h.isEmpty()) return null
        val ipv4Literal = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
        if (ipv4Literal.matches(h)) return h
        return try {
            val all = InetAddress.getAllByName(h)
            all.firstOrNull { it is Inet4Address }?.hostAddress
        } catch (_: Throwable) {
            null
        }
    }

    fun stopSipRelay() {
        try {
            Tsbridge.stopSipRelay()
        } catch (_: Exception) {
        }
        _state.update { it.copy(relayPort = 0) }
    }

    fun resetCallRelays() {
        try {
            Tsbridge.resetCallRelays()
        } catch (e: Exception) {
            SipNative.appendLog("[tsnet] resetCallRelays error: ${e.message}")
        }
    }

    private fun parsePeers(jsonStr: String): List<TailscalePeer> {
        if (jsonStr.isBlank() || jsonStr == "null") return emptyList()
        return try {
            val arr = JSONArray(jsonStr)
            List(arr.length()) { i ->
                val obj = arr.getJSONObject(i)
                TailscalePeer(
                    hostname = obj.optString("hostname", "peer"),
                    ip = obj.optString("ip", ""),
                    online = obj.optBoolean("online", false)
                )
            }.sortedByDescending { it.online }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
