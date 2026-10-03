package net.urage.taskitty.android

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Keeps plaintext companion traffic on an explicitly local LAN boundary. */
object EndpointPolicy {
    fun desktop(endpoint: String): String {
        val url = parse(endpoint)
        if (url.isHttps) return url.toString().trimEnd('/')
        require(url.scheme == "http" && url.port == DesktopDiscovery.COMPANION_PORT && privateIpv4(url.host)) {
            "Plaintext desktop connections must use a private-LAN IPv4 address on the Taskitty companion port. Use HTTPS for every other server."
        }
        return url.toString().trimEnd('/')
    }

    fun shared(endpoint: String): String {
        val url = parse(endpoint)
        require(url.isHttps) { "Shared workspaces require an HTTPS service URL." }
        return url.toString().trimEnd('/')
    }

    private fun parse(endpoint: String) = requireNotNull(endpoint.trim().toHttpUrlOrNull()) {
        "Enter a valid server URL."
    }.also { url ->
        require(url.username.isBlank() && url.password.isBlank() && url.query == null && url.fragment == null && url.encodedPath == "/") {
            "Use a server address without credentials, a query, or a path."
        }
    }

    private fun privateIpv4(host: String): Boolean {
        val octets = host.split('.').takeIf { it.size == 4 }?.map { it.toIntOrNull() } ?: return false
        if (octets.any { it == null || it !in 0..255 }) return false
        val (a, b) = octets.filterNotNull()
        return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
    }
}
