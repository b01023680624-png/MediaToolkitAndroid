package com.mediatoolkit.android.core

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

enum class DnsMode(val id: String, val label: String) {
    SYSTEM_IPV4_FIRST("system_ipv4", "System (IPv4 First)"),
    CLOUDFLARE_DOH("cloudflare", "Cloudflare 1.1.1.1"),
    GOOGLE_DOH("google", "Google 8.8.8.8");

    companion object {
        fun fromId(raw: String?): DnsMode =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: SYSTEM_IPV4_FIRST
    }
}

/**
 * Fast, cached, IPv4-prioritized DNS resolver for OkHttp 4.12 (which lacks Happy Eyeballs).
 *
 * - Caches lookups for 5 minutes so 1,500+ segment fetches don't stall on repeated Android netd lookups.
 * - Sorts IPv4 before IPv6 (with IPv6 kept as fallback) to prevent slow/broken mobile/VPN IPv6 paths.
 * - Supports optional Cloudflare 1.1.1.1 / Google 8.8.8.8 DNS-over-HTTPS with automatic fallback to System DNS.
 */
class SmartDns(
    initialMode: DnsMode = DnsMode.SYSTEM_IPV4_FIRST,
    private val systemLookup: (String) -> List<InetAddress> = { Dns.SYSTEM.lookup(it) },
    private val dohSocketFactory: SocketFactory? = null
) : Dns {

    private data class CacheEntry(val addresses: List<InetAddress>, val expiresAtMs: Long)

    @Volatile
    var mode: DnsMode = initialMode
        set(value) {
            if (field != value) {
                field = value
                cache.clear()
            }
        }

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    // Tiny dedicated bootstrap client that connects directly to 1.1.1.1 / 8.8.8.8 IPs (never recurses into SmartDns)
    private val dohClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .apply {
                if (dohSocketFactory != null) {
                    socketFactory(dohSocketFactory)
                }
            }
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    fun clearCache() {
        cache.clear()
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val host = hostname.trim()
        if (host.isEmpty()) throw UnknownHostException("Empty hostname")

        // Literal IP addresses bypass DoH and caching
        if (isIpLiteral(host)) {
            return listOf(InetAddress.getByName(host))
        }

        val now = System.currentTimeMillis()
        cache[host]?.let { entry ->
            if (entry.expiresAtMs > now && entry.addresses.isNotEmpty()) {
                return entry.addresses
            }
        }

        val resolved: List<InetAddress> = when (mode) {
            DnsMode.SYSTEM_IPV4_FIRST -> resolveSystemIpv4First(host)
            DnsMode.CLOUDFLARE_DOH -> resolveDoh(host, "https://1.1.1.1/dns-query?name=$host&type=A")
                .ifEmpty { resolveSystemIpv4First(host) }
            DnsMode.GOOGLE_DOH -> resolveDoh(host, "https://8.8.8.8/resolve?name=$host&type=A")
                .ifEmpty { resolveSystemIpv4First(host) }
        }

        if (resolved.isEmpty()) {
            throw UnknownHostException("No addresses found for $host")
        }

        cache[host] = CacheEntry(resolved, now + CACHE_TTL_MS)
        return resolved
    }

    private fun resolveSystemIpv4First(host: String): List<InetAddress> {
        val raw = try {
            systemLookup(host)
        } catch (_: Exception) {
            Dns.SYSTEM.lookup(host)
        }
        return sortIpv4First(raw)
    }

    private fun resolveDoh(host: String, url: String): List<InetAddress> {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/dns-json")
                .build()
            dohClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val body = resp.body?.string().orEmpty()
                parseDohIpv4Answers(body)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    companion object {
        private const val CACHE_TTL_MS = 5L * 60L * 1000L // 5 minutes
        private val IPV4_RE = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

        fun isIpLiteral(host: String): Boolean =
            IPV4_RE.matches(host) || host.contains(':')

        fun sortIpv4First(addresses: List<InetAddress>): List<InetAddress> {
            if (addresses.size <= 1) return addresses
            val v4 = addresses.filterIsInstance<Inet4Address>()
            val others = addresses.filter { it !is Inet4Address }
            return v4 + others
        }

        fun parseDohIpv4Answers(jsonBody: String): List<InetAddress> {
            if (jsonBody.isBlank()) return emptyList()
            return try {
                val root = JSONObject(jsonBody)
                val answers = root.optJSONArray("Answer") ?: return emptyList()
                val ips = mutableListOf<InetAddress>()
                for (i in 0 until answers.length()) {
                    val ans = answers.optJSONObject(i) ?: continue
                    // DNS Record Type 1 = A (IPv4)
                    if (ans.optInt("type", -1) == 1) {
                        val data = ans.optString("data", "").trim()
                        if (IPV4_RE.matches(data)) {
                            runCatching { InetAddress.getByName(data) }.getOrNull()?.let { ips += it }
                        }
                    }
                }
                ips
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
}

/**
 * Wraps the system SocketFactory to set TCP_NODELAY and a generous 256 KB receive buffer
 * on every segment socket for steadier high-BDP throughput over 4G+, Wi-Fi, and VPN tunnels.
 */
class TunedSocketFactory(
    private val delegate: SocketFactory = getDefault(),
    private val receiveBufferBytes: Int = 256 * 1024
) : SocketFactory() {

    private fun tune(s: Socket): Socket {
        runCatching { s.tcpNoDelay = true }
        runCatching { s.receiveBufferSize = receiveBufferBytes }
        return s
    }

    override fun createSocket(): Socket = tune(delegate.createSocket())

    override fun createSocket(host: String?, port: Int): Socket =
        tune(delegate.createSocket(host, port))

    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        tune(delegate.createSocket(host, port, localHost, localPort))

    override fun createSocket(host: InetAddress?, port: Int): Socket =
        tune(delegate.createSocket(host, port))

    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        tune(delegate.createSocket(address, port, localAddress, localPort))
}
