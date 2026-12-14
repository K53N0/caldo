package it.caldo

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress

class RouteTest {
    private fun a(s: String) = InetAddress.getByName(s)
    private val heater = a("192.168.40.10")
    private fun wifi(vararg p: Pair<String,Int>) = NetInfo(true, false, p.map { a(it.first) to it.second })
    private fun vpn(vararg p: Pair<String,Int>) = NetInfo(false, true, p.map { a(it.first) to it.second })
    private val cellular = NetInfo(false, false, listOf(a("10.20.30.40") to 30))

    @Test fun homeWifi() = assertEquals(Via.WIFI, routeVerdict(heater, listOf(wifi("192.168.40.33" to 24), cellular)))

    @Test fun otherWifi() = assertEquals(null, routeVerdict(heater, listOf(wifi("192.168.7.33" to 24))))

    @Test fun tunnelWithLanRoute() =
        assertEquals(Via.VPN, routeVerdict(heater, listOf(cellular, vpn("10.6.0.0" to 24, "192.168.40.0" to 24))))

    @Test fun hostRouteCounts() = assertEquals(Via.VPN, routeVerdict(heater, listOf(vpn("192.168.40.10" to 32))))

    @Test fun meshVpnWithoutLanRoute() = assertEquals(null, routeVerdict(heater, listOf(cellular, vpn("100.64.0.0" to 10))))

    @Test fun defaultRouteIsNotTrust() = assertEquals(null, routeVerdict(heater, listOf(cellular, vpn())))

    @Test fun wifiWinsOverTunnel() =
        assertEquals(Via.WIFI, routeVerdict(heater, listOf(vpn("192.168.40.0" to 24), wifi("192.168.40.33" to 24))))

    @Test fun prefixMath() {
        assertEquals(true, covers(a("192.168.40.0"), 23, a("192.168.41.200")))
        assertEquals(false, covers(a("192.168.40.0"), 24, a("192.168.41.1")))
        assertEquals(false, covers(a("0.0.0.0"), 0, heater))
        assertEquals(false, covers(a("fe80::1"), 64, heater))
    }
}
