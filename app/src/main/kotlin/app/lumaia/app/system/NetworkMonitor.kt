package app.lumaia.app.system

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import app.lumaia.core.model.NetworkState
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Local network status: usable IPv4 addresses (Wi-Fi client, the phone's own hotspot, USB
 * tethering), Wi-Fi link quality and hints such as 2.4 GHz band or a Windows mobile hotspot.
 * Works fully offline; nothing is sent anywhere.
 */
class NetworkMonitor(private val context: Context) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private val _state = MutableStateFlow(NetworkState())
    val state: StateFlow<NetworkState> = _state
    @Volatile var port = 8080
    @Volatile private var wifiInfo: WifiInfo? = null

    @androidx.annotation.RequiresApi(31)
    private inner class Callback(flags: Int) : ConnectivityManager.NetworkCallback(flags) {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (Build.VERSION.SDK_INT >= 31) (caps.transportInfo as? WifiInfo)?.let { wifiInfo = it }
            refresh()
        }
        override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = refresh()
        override fun onLost(network: Network) { wifiInfo = null; refresh() }
    }

    private inner class LegacyCallback : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refresh()
        override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = refresh()
        override fun onLost(network: Network) { wifiInfo = null; refresh() }
    }

    private val callback: ConnectivityManager.NetworkCallback =
        if (Build.VERSION.SDK_INT >= 31) Callback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) else LegacyCallback()

    fun start() {
        runCatching {
            cm.registerNetworkCallback(android.net.NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback)
        }
        refresh()
    }

    fun stop() { runCatching { cm.unregisterNetworkCallback(callback) } }

    data class Address(val iface: String, val ip: String)

    /** Address chosen by the user for the pairing QR (e.g. the phone's own hotspot while also on Wi-Fi). */
    @Volatile var preferredIp: String? = null

    fun addresses(): List<Address> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { ni ->
            ni.inetAddresses.toList().filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }
                .map { Address(ni.name, it.hostAddress ?: "") }
        }.filter { it.ip.isNotEmpty() && !it.iface.startsWith("rmnet") && !it.iface.startsWith("ccmni") && !it.iface.startsWith("dummy") && !it.iface.startsWith("tun") }
    }.getOrDefault(emptyList())

    /** Prefers a Wi-Fi client address, then the phone's own hotspot, then anything private. */
    fun primaryIp(list: List<Address> = addresses()): String? =
        (list.firstOrNull { it.iface.startsWith("wlan") }
            ?: list.firstOrNull { isHotspotIface(it.iface) }
            ?: list.firstOrNull { it.iface.startsWith("rndis") || it.iface.startsWith("usb") || it.iface.startsWith("eth") }
            ?: list.firstOrNull())?.ip

    private fun isHotspotIface(name: String) = name.startsWith("swlan") || name.startsWith("ap") || name.startsWith("softap") || name == "wlan1"

    fun refresh() {
        val list = addresses()
        val ip = preferredIp?.takeIf { p -> list.any { it.ip == p } } ?: primaryIp(list)
        @Suppress("DEPRECATION")
        val info = wifiInfo ?: runCatching { wifi.connectionInfo }.getOrNull()
        val connected = info != null && info.networkId != -1 || list.any { it.iface.startsWith("wlan") }
        val rssi = info?.rssi?.takeIf { connected && it > -127 && it < 0 }
        val freq = info?.frequency?.takeIf { connected && it > 0 }
        val link = info?.linkSpeed?.takeIf { connected && it > 0 }
        val ssid = info?.ssid?.takeIf { connected && it != WifiManager.UNKNOWN_SSID && it.isNotBlank() }?.trim('"')
        val hotspotOn = list.any { isHotspotIface(it.iface) }
        val warnings = buildList {
            if (ip == null) add("no_network")
            if (freq != null && freq < 3000) add("band_24ghz")
            if (rssi != null && rssi < -70) add("weak_signal")
        }
        val hint = when {
            hotspotOn -> "phone_hotspot"
            ip?.startsWith("192.168.137.") == true -> "windows_hotspot"
            else -> null
        }
        _state.value = NetworkState(ip = ip, port = port, interfaces = list.map { "${it.iface} ${it.ip}" }, ssid = ssid,
            rssiDbm = rssi, linkMbps = link, frequencyMhz = freq, hotspotHint = hint, warnings = warnings)
    }
}
