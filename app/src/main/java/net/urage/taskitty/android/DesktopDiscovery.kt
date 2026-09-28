package net.urage.taskitty.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Bounded Wi-Fi subnet scan for the opt-in Taskitty companion listener. */
object DesktopDiscovery {
    const val COMPANION_PORT = 38474

    fun scan(context: Context): List<String> {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        val links: LinkProperties = cm.getLinkProperties(cm.activeNetwork) ?: return emptyList()
        val address = links.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress } ?: return emptyList()
        val bytes = address.address
        // Deliberately limit scanning to the local /24: it is fast, avoids probing
        // routed networks, and covers normal home/office Wi-Fi deployments.
        val prefix = "${bytes[0].toInt() and 255}.${bytes[1].toInt() and 255}.${bytes[2].toInt() and 255}"
        val pool = Executors.newFixedThreadPool(24)
        return try {
            (1..254).map { last -> Callable {
                val host = "$prefix.$last"
                if (host == address.hostAddress) null else runCatching {
                    Socket().use { socket -> socket.connect(InetSocketAddress(host, COMPANION_PORT), 350) }
                    "http://$host:$COMPANION_PORT"
                }.getOrNull()
            } }.let(pool::invokeAll).mapNotNull { runCatching { it.get() }.getOrNull() }
        } finally { pool.shutdownNow() }
    }
}
