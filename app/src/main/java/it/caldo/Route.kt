package it.caldo

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress

internal enum class Via(val label: String) { WIFI("Wi-Fi"), VPN("VPN") }

/** One Android network reduced to what the route check needs. */
internal data class NetInfo(val wifi: Boolean, val vpn: Boolean, val prefixes: List<Pair<InetAddress,Int>>)

internal fun covers(prefix: InetAddress, length: Int, ip: InetAddress): Boolean {
    if (prefix !is Inet4Address || ip !is Inet4Address || length !in 1..32) return false
    val a = prefix.address; val b = ip.address
    for (bit in 0 until length) {
        val mask = 0x80 ushr (bit % 8)
        if ((a[bit/8].toInt() and mask) != (b[bit/8].toInt() and mask)) return false
    }
    return true
}

/**
 * A heater is reachable over plain Wi-Fi whose own subnet holds its address, or over a VPN
 * (such as a WireGuard tunnel to the home router) with an explicit, non-default route to it.
 * A default route alone is not trust: it would send LAN packets to whatever network the VPN reaches.
 */
internal fun routeVerdict(ip: InetAddress, networks: List<NetInfo>): Via? {
    networks.firstOrNull { it.wifi && !it.vpn && it.prefixes.any { (p,l) -> covers(p,l,ip) } }?.let { return Via.WIFI }
    networks.firstOrNull { it.vpn && it.prefixes.any { (p,l) -> covers(p,l,ip) } }?.let { return Via.VPN }
    return null
}

internal fun Context.networks(): List<NetInfo> {
    val cm = getSystemService(ConnectivityManager::class.java)
    @Suppress("DEPRECATION")
    return cm.allNetworks.mapNotNull { n ->
        val c = cm.getNetworkCapabilities(n) ?: return@mapNotNull null
        val lp = cm.getLinkProperties(n) ?: return@mapNotNull null
        val vpn = c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        val prefixes = if (vpn) lp.routes.filter { !it.isDefaultRoute && it.destination.prefixLength > 0 }
            .map { it.destination.address to it.destination.prefixLength }
        else lp.linkAddresses.map { it.address to it.prefixLength }
        NetInfo(c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI), vpn, prefixes)
    }
}

internal fun Context.routeTo(ip: String): Via? =
    runCatching { routeVerdict(privateIp(ip), networks()) }.getOrNull()

internal fun Context.requireRoute(ip: String): Via =
    routeTo(ip) ?: throw IOException("Connect to home Wi-Fi or the home VPN, then reconnect.")
