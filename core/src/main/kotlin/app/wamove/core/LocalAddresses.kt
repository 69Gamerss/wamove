package app.wamove.core

import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException

/** Addresses under which another phone nearby can reach this one: Wi-Fi and hotspot, not mobile data or VPN. */
object LocalAddresses {
    private val ELSEWHERE = Regex("^(rmnet|ccmni|pdp|wwan|ppp|tun|tap|wg|ipsec|clat|v4-|dummy|lo).*")

    fun find(): List<String> = try {
        pick(
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp }.flatMap { card ->
                card.inetAddresses.toList().filterIsInstance<Inet4Address>().map { card.name to it }
            },
        )
    } catch (_: SocketException) {
        emptyList()
    }

    internal fun pick(found: List<Pair<String, Inet4Address>>): List<String> =
        found.filter { (card, address) -> !card.matches(ELSEWHERE) && address.isSiteLocalAddress }
            .sortedBy { (card, _) -> if (card.startsWith("wlan")) 0 else 1 }
            .mapNotNull { it.second.hostAddress }.distinct()
}
