package com.mediatoolkit.android.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

enum class NetworkBoostMode(val id: String, val label: String, val shortLabel: String) {
    OFF("off", "Off (Single Network)", "Off"),
    WIFI_PLUS_CELLULAR("wifi_cell", "Wi-Fi + Mobile Data", "Wi-Fi + Data"),
    DUAL_WIFI("dual_wifi", "Dual Wi-Fi (Wi-Fi 1 + Wi-Fi 2)", "Dual Wi-Fi"),
    ALL_AVAILABLE("all", "All Available (Dual Wi-Fi + Data)", "All Links");

    val usesCellular: Boolean
        get() = this == WIFI_PLUS_CELLULAR || this == ALL_AVAILABLE

    val usesDualWifi: Boolean
        get() = this == DUAL_WIFI || this == ALL_AVAILABLE

    companion object {
        fun fromId(raw: String?): NetworkBoostMode =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: OFF
    }
}

enum class RouteTransport(val defaultLabel: String) {
    DEFAULT("Default"),
    VPN("VPN"),
    WIFI("Wi-Fi"),
    CELLULAR("Mobile Data"),
    ETHERNET("Ethernet")
}

data class RouteDescriptor(
    val id: String,
    val label: String,
    val transport: RouteTransport,
    val isPrimary: Boolean
)

data class SegmentRoute(
    val descriptor: RouteDescriptor,
    val client: OkHttpClient
)

data class NetworkBoostSnapshot(
    val mode: NetworkBoostMode = NetworkBoostMode.OFF,
    val activeLinkLabels: List<String> = emptyList(),
    val dualWifiSupported: Boolean = false,
    val dualWifiSystemEnabled: Boolean = false,
    val vpnActive: Boolean = false,
    val radioLeaseActive: Boolean = false
) {
    val activeLinkCount: Int get() = activeLinkLabels.size

    fun statusSummary(): String {
        if (mode == NetworkBoostMode.OFF) {
            return "Single active network (standard Android routing)."
        }
        if (activeLinkLabels.size >= 2) {
            return "Bonding ${activeLinkLabels.size} links: ${activeLinkLabels.joinToString(" + ")}"
        }
        if (activeLinkLabels.size == 1) {
            val only = activeLinkLabels.first()
            return when {
                mode == NetworkBoostMode.WIFI_PLUS_CELLULAR ->
                    "1 link ready ($only) — turn on both Wi-Fi & Mobile Data to combine speeds."
                mode == NetworkBoostMode.DUAL_WIFI ->
                    "1 Wi-Fi link ready ($only) — connect a 2nd Wi-Fi band/router in Dual Wi-Fi settings."
                else ->
                    "1 link ready ($only) — enable Mobile Data or Dual Wi-Fi to add extra speed."
            }
        }
        return "Waiting for active network links..."
    }
}

data class RouteCandidate(
    val id: String,
    val isPrimary: Boolean,
    val inFlight: Int,
    val completedSegments: Int,
    val speedBytesPerSec: Long
)

/**
 * Per-job multipath scheduler that dynamically distributes HLS/DASH segments across
 * 1..3 concurrent network routes (e.g. Wi-Fi 5G + Wi-Fi 2.4G + 5G Mobile Data).
 *
 * - Balances concurrency proportionally to each network's live measured speed.
 * - Caps untested secondary links to 2 warm-up workers until IP compatibility & speed are verified.
 * - Prevents tail stalls at 98%-100% by keeping slow links (<35% of fastest speed) off the final batch.
 * - Automatically disables a secondary link for the job if the CDN locks tokens to a single IP (HTTP 401/403)
 *   or if a secondary link cannot reach the host, immediately retrying the segment on the Primary link.
 */
class MultipathJobSession(
    private val routeProvider: () -> List<SegmentRoute>
) {
    private class RouteStats(@Volatile var descriptor: RouteDescriptor) {
        val speedTracker = SpeedTracker(windowMs = 3000L, bucketMs = 250L)
        val inFlight = AtomicInteger(0)
        val completedSegments = AtomicInteger(0)
        val totalBytes = AtomicLong(0L)
        val consecutiveAuthErrors = AtomicInteger(0)
        val consecutiveIoErrors = AtomicInteger(0)
        val disabled = AtomicBoolean(false)
        val disableReasonLogged = AtomicBoolean(false)
    }

    data class Lease(
        val route: SegmentRoute,
        private val releaseFn: () -> Unit
    ) {
        private val released = AtomicBoolean(false)
        fun release() {
            if (released.compareAndSet(false, true)) {
                releaseFn()
            }
        }
    }

    private val statsMap = ConcurrentHashMap<String, RouteStats>()

    private fun statsFor(desc: RouteDescriptor): RouteStats =
        statsMap.compute(desc.id) { _, existing ->
            if (existing == null) RouteStats(desc) else existing.also { it.descriptor = desc }
        }!!

    fun acquirePrimaryOnly(): Lease {
        val routes = routeProvider()
        val chosen = routes.firstOrNull { it.descriptor.isPrimary } ?: routes.first()
        val st = statsFor(chosen.descriptor)
        st.inFlight.incrementAndGet()
        return Lease(chosen) { st.inFlight.decrementAndGet() }
    }

    fun acquireRoute(totalWorkers: Int, remainingQueueSegments: Int): Lease {
        val routes = routeProvider()
        val healthy = routes.filter { !statsFor(it.descriptor).disabled.get() }
            .ifEmpty { listOf(routes.firstOrNull { it.descriptor.isPrimary } ?: routes.first()) }

        if (healthy.size == 1) {
            val only = healthy.first()
            val st = statsFor(only.descriptor)
            st.inFlight.incrementAndGet()
            return Lease(only) { st.inFlight.decrementAndGet() }
        }

        val candidates = healthy.map { r ->
            val st = statsFor(r.descriptor)
            RouteCandidate(
                id = r.descriptor.id,
                isPrimary = r.descriptor.isPrimary,
                inFlight = st.inFlight.get().coerceAtLeast(0),
                completedSegments = st.completedSegments.get(),
                speedBytesPerSec = st.speedTracker.bytesPerSecond()
            )
        }
        val idx = chooseBestRouteIndex(
            candidates = candidates,
            totalWorkers = totalWorkers.coerceAtLeast(1),
            remainingQueueSegments = remainingQueueSegments.coerceAtLeast(0)
        )
        val chosen = healthy[idx.coerceIn(0, healthy.lastIndex)]
        val st = statsFor(chosen.descriptor)
        st.inFlight.incrementAndGet()
        return Lease(chosen) { st.inFlight.decrementAndGet() }
    }

    fun onChunkBytes(routeId: String, bytes: Long) {
        val st = statsMap[routeId] ?: return
        st.speedTracker.recordBytes(bytes)
        st.totalBytes.addAndGet(bytes)
    }

    fun onSegmentSuccess(routeId: String) {
        val st = statsMap[routeId] ?: return
        st.completedSegments.incrementAndGet()
        st.consecutiveAuthErrors.set(0)
        st.consecutiveIoErrors.set(0)
    }

    private fun anyOtherHealthyRouteExists(excludeRouteId: String): Boolean {
        val routes = routeProvider()
        return routes.any { r ->
            r.descriptor.id != excludeRouteId && !statsFor(r.descriptor).disabled.get()
        }
    }

    private fun primaryHasSucceeded(): Boolean {
        return statsMap.values.any { it.descriptor.isPrimary && it.completedSegments.get() > 0 }
    }

    /**
     * Returns true if [routeId] is a secondary boost link and the caller should immediately
     * retry this segment on the Primary link instead of treating the stream token as expired.
     */
    fun onAuthHttpError(routeId: String, httpCode: Int, onLog: (String) -> Unit): Boolean {
        val st = statsMap[routeId] ?: return false
        if (st.descriptor.isPrimary || !anyOtherHealthyRouteExists(routeId)) {
            return false
        }
        val hits = st.consecutiveAuthErrors.incrementAndGet()
        val threshold = if (primaryHasSucceeded()) 1 else 2
        if (hits >= threshold) {
            st.disabled.set(true)
            if (st.disableReasonLogged.compareAndSet(false, true)) {
                onLog(
                    "Note: ${st.descriptor.label} got HTTP $httpCode (stream token is locked to Primary IP) — " +
                        "continuing download at full speed on primary network."
                )
            }
        }
        return true
    }

    /**
     * Returns true if [routeId] is a secondary boost link that failed with an IO/timeout error
     * and the segment should be retried on the Primary link.
     */
    fun onIoError(routeId: String, errorMsg: String, onLog: (String) -> Unit): Boolean {
        val st = statsMap[routeId] ?: return false
        if (st.descriptor.isPrimary || !anyOtherHealthyRouteExists(routeId)) {
            return false
        }
        val hits = st.consecutiveIoErrors.incrementAndGet()
        val threshold = if (primaryHasSucceeded()) 3 else 4
        if (hits >= threshold) {
            st.disabled.set(true)
            if (st.disableReasonLogged.compareAndSet(false, true)) {
                onLog(
                    "Note: ${st.descriptor.label} could not reach server (${errorMsg.take(60)}) — " +
                        "continuing download on primary network."
                )
            }
            return true
        }
        return primaryHasSucceeded() && hits >= 2
    }

    fun formatLiveBoostLine(): String {
        val routes = routeProvider()
        val healthy = routes.filter { !statsFor(it.descriptor).disabled.get() }
        if (healthy.size < 2) return ""
        val parts = healthy.map { r ->
            val spd = statsFor(r.descriptor).speedTracker.bytesPerSecond()
            val spdStr = if (spd > 0L) FormatUtils.formatSpeed(spd) else "0 B/s"
            "${r.descriptor.label} $spdStr"
        }
        return "⚡ Boost: ${parts.joinToString(" + ")}"
    }

    companion object {
        private const val TAIL_FAST_SPEED_THRESHOLD_BPS = 256L * 1024L
        private const val TAIL_MIN_RATIO_PCT = 35L
        private const val MIN_SPEED_FLOOR_BPS = 32L * 1024L

        fun chooseBestRouteIndex(
            candidates: List<RouteCandidate>,
            totalWorkers: Int,
            remainingQueueSegments: Int
        ): Int {
            if (candidates.size <= 1) return 0

            // 1. Tail-straggler guard: in the final batch of segments, avoid handing segments
            //    to an untested or slow link (< 35% of the fastest link's throughput).
            var eligibleIndices = candidates.indices.toList()
            if (remainingQueueSegments <= totalWorkers) {
                val maxSpeed = candidates.maxOf { it.speedBytesPerSec }
                if (maxSpeed >= TAIL_FAST_SPEED_THRESHOLD_BPS) {
                    val fastEnough = eligibleIndices.filter { idx ->
                        val c = candidates[idx]
                        c.completedSegments > 0 &&
                            c.speedBytesPerSec * 100L >= maxSpeed * TAIL_MIN_RATIO_PCT
                    }
                    if (fastEnough.isNotEmpty()) {
                        eligibleIndices = fastEnough
                    }
                }
            }
            if (eligibleIndices.size == 1) return eligibleIndices.first()

            // 2. Compute speed weights and max-in-flight caps for each eligible route
            val totalSpeed = eligibleIndices.sumOf { candidates[it].speedBytesPerSec }
            val secondaryCount = eligibleIndices.count { !candidates[it].isPrimary }.coerceAtLeast(1)

            val weights = DoubleArray(candidates.size)
            val caps = IntArray(candidates.size)

            for (idx in eligibleIndices) {
                val c = candidates[idx]
                val w = if (totalSpeed <= 0L) {
                    if (c.isPrimary) 0.60 else (0.40 / secondaryCount.toDouble())
                } else {
                    c.speedBytesPerSec.coerceAtLeast(MIN_SPEED_FLOOR_BPS).toDouble() / totalSpeed.toDouble()
                }
                weights[idx] = w.coerceAtLeast(0.05)

                caps[idx] = when {
                    // Warm-up cap: send at most 2 probe workers on an untested secondary route
                    !c.isPrimary && c.completedSegments < 2 && c.speedBytesPerSec <= 0L -> 2
                    // Very slow secondary (<10% of combined >512 KB/s): trickle at most 1 worker
                    !c.isPrimary && totalSpeed > 512L * 1024L && c.speedBytesPerSec < totalSpeed / 10L -> 1
                    c.isPrimary -> totalWorkers
                    else -> (totalWorkers.toDouble() * w).roundToInt().coerceIn(2, totalWorkers)
                }
            }

            // 3. Prefer routes under their in-flight cap with the lowest (inFlight / weight) load ratio
            val underCap = eligibleIndices.filter { candidates[it].inFlight < caps[it] }
                .ifEmpty { eligibleIndices }

            return underCap.minWithOrNull(
                compareBy<Int> { idx -> candidates[idx].inFlight.toDouble() / weights[idx] }
                    .thenByDescending { idx -> candidates[idx].isPrimary }
            ) ?: eligibleIndices.first()
        }

        fun wifiBandSuffixFromFrequencyMhz(freqMhz: Int): String = when (freqMhz) {
            in 2400..2499 -> "2.4G"
            in 4900..5924 -> "5G"
            in 5925..7125 -> "6G"
            else -> ""
        }
    }
}

/**
 * Manages Android multi-network discovery, Xiaomi/Android 13+ Dual-Wi-Fi (STA+STA) and
 * Wi-Fi + Cellular simultaneous radio leases, and per-Network bound OkHttpClients + SmartDns.
 */
class MultiNetworkManager(
    context: Context,
    private val fetcher: ManifestFetcher,
    initialMode: NetworkBoostMode = NetworkBoostMode.OFF
) {
    private val appContext = context.applicationContext
    private val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private data class TrackedNet(
        val network: Network,
        val handle: Long,
        val transport: RouteTransport,
        val interfaceName: String,
        val hasAddresses: Boolean,
        val isMetered: Boolean,
        val isValidated: Boolean,
        val wifiFreqMhz: Int
    )

    private class BoundClientBundle(
        val handle: Long,
        val smartDns: SmartDns,
        val pool: ConnectionPool,
        val http1Client: OkHttpClient,
        val http2Client: OkHttpClient
    ) {
        fun activeClient(forceHttp1: Boolean): OkHttpClient =
            if (forceHttp1) http1Client else http2Client

        fun shutdown() {
            runCatching { pool.evictAll() }
        }
    }

    private val trackedNetworks = ConcurrentHashMap<Network, TrackedNet>()
    private val boundClients = ConcurrentHashMap<Long, BoundClientBundle>()
    private val leaseHolders = Collections.synchronizedSet(mutableSetOf<String>())
    private val activeRequestCallbacks = Collections.synchronizedList(mutableListOf<ConnectivityManager.NetworkCallback>())
    private val requestLock = Any()
    private var previewReleaseJob: Job? = null
    private var idleReleaseJob: Job? = null

    @Volatile
    var mode: NetworkBoostMode = initialMode
        set(value) {
            val changed = field != value
            field = value
            if (changed) {
                syncRadioRequests()
                if (value != NetworkBoostMode.OFF) {
                    pulsePreviewLease(durationMs = 35_000L)
                }
                publishSnapshot()
            }
        }

    private val _snapshot = MutableStateFlow(NetworkBoostSnapshot(mode = initialMode))
    val snapshot: StateFlow<NetworkBoostSnapshot> = _snapshot.asStateFlow()

    init {
        registerPassiveObserver()
        seedCurrentActiveNetwork()
        publishSnapshot()
    }

    fun onDnsModeChanged(newDnsMode: DnsMode) {
        for (b in boundClients.values) {
            b.smartDns.mode = newDnsMode
        }
    }

    /**
     * Keeps secondary Cellular / Dual-Wi-Fi radios awake while [holderId] (e.g. `"job:<id>"`) is downloading.
     */
    fun acquireLease(holderId: String) {
        idleReleaseJob?.cancel()
        leaseHolders.add(holderId)
        syncRadioRequests()
        publishSnapshot()
    }

    /**
     * Releases [holderId]'s radio lease; once all active downloads finish, waits 20s before letting
     * auxiliary Cellular/Wi-Fi2 radios sleep so back-to-back batch downloads stay hot.
     */
    fun releaseLease(holderId: String) {
        leaseHolders.remove(holderId)
        if (leaseHolders.isEmpty()) {
            idleReleaseJob?.cancel()
            idleReleaseJob = scope.launch {
                delay(20_000L)
                if (leaseHolders.isEmpty()) {
                    syncRadioRequests()
                    publishSnapshot()
                }
            }
        }
    }

    /**
     * Wakes boost links for [durationMs] so the user can immediately verify active links in Settings.
     */
    fun pulsePreviewLease(durationMs: Long = 35_000L) {
        if (mode == NetworkBoostMode.OFF) return
        previewReleaseJob?.cancel()
        acquireLease("ui_preview")
        previewReleaseJob = scope.launch {
            delay(durationMs)
            leaseHolders.remove("ui_preview")
            if (leaseHolders.isEmpty()) {
                syncRadioRequests()
                publishSnapshot()
            }
        }
    }

    /**
     * Fixes Xiaomi HyperOS false auto-pauses when an auxiliary Network Acceleration link disconnects
     * while the primary Wi-Fi or mobile network is still online!
     */
    fun hasAnyUsableNetwork(wifiOnlyMode: Boolean, excludingNetwork: Network? = null): Boolean {
        val survivors = trackedNetworks.values.filter { t ->
            t.network != excludingNetwork && t.hasAddresses
        }
        if (survivors.isNotEmpty()) {
            return if (wifiOnlyMode) {
                survivors.any {
                    it.transport == RouteTransport.WIFI ||
                        it.transport == RouteTransport.ETHERNET ||
                        !it.isMetered
                }
            } else {
                true
            }
        }
        // Fallback check on activeNetwork if not equal to excludingNetwork
        return try {
            val active = cm.activeNetwork
            if (active == null || active == excludingNetwork) return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
            if (wifiOnlyMode) {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            } else {
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    fun createJobSession(wifiOnlyMode: Boolean): MultipathJobSession =
        MultipathJobSession { resolveActiveRoutes(wifiOnlyMode) }

    fun resolveActiveRoutes(wifiOnlyMode: Boolean): List<SegmentRoute> {
        val currentMode = mode
        val defaultRoute = SegmentRoute(
            descriptor = RouteDescriptor(
                id = "default",
                label = "Primary",
                transport = RouteTransport.DEFAULT,
                isPrimary = true
            ),
            client = fetcher.activeSegmentClient()
        )
        if (currentMode == NetworkBoostMode.OFF) {
            return listOf(defaultRoute)
        }

        val candidates = deduplicatedNetworks()
        if (candidates.isEmpty()) {
            return listOf(defaultRoute)
        }

        val activeNet = runCatching { cm.activeNetwork }.getOrNull()
        val activeCaps = activeNet?.let { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }
        val vpnActive = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true ||
            candidates.any { it.transport == RouteTransport.VPN }

        val wifiNets = candidates
            .filter { it.transport == RouteTransport.WIFI }
            .sortedWith(
                compareByDescending<TrackedNet> { it.network == activeNet }
                    .thenByDescending { it.isValidated }
                    .thenBy { it.interfaceName }
            )
        val ethernetNets = candidates.filter { it.transport == RouteTransport.ETHERNET }
        val cellNets = candidates
            .filter { it.transport == RouteTransport.CELLULAR }
            .sortedByDescending { it.isValidated }

        val routes = mutableListOf<SegmentRoute>()

        if (vpnActive) {
            // Keep Primary traffic routed safely through the active VPN tunnel!
            routes += SegmentRoute(
                descriptor = RouteDescriptor(
                    id = "vpn_primary",
                    label = "VPN",
                    transport = RouteTransport.VPN,
                    isPrimary = true
                ),
                client = fetcher.activeSegmentClient()
            )
            // Add auxiliary physical radios (if reachable directly without VPN, speeds combine;
            // if blocked without VPN, MultipathJobSession auto-disables the secondary path in <1s).
            if (currentMode.usesDualWifi && wifiNets.size >= 2) {
                val secondaryWifi = wifiNets[1]
                routes += buildBoundSegmentRoute(
                    net = secondaryWifi,
                    label = formatWifiLabel(secondaryWifi, index = 2, totalWifi = wifiNets.size),
                    isPrimary = false
                )
            }
            if (currentMode.usesCellular && !wifiOnlyMode && cellNets.isNotEmpty()) {
                val cell = cellNets.first()
                routes += buildBoundSegmentRoute(
                    net = cell,
                    label = "Mobile Data",
                    isPrimary = false
                )
            }
            return routes
        }

        // Standard (non-VPN) explicit per-network socket binding
        if (ethernetNets.isNotEmpty()) {
            val eth = ethernetNets.first()
            routes += buildBoundSegmentRoute(eth, label = "Ethernet", isPrimary = routes.isEmpty())
        }

        if (wifiNets.isNotEmpty()) {
            val maxWifi = if (currentMode.usesDualWifi) 2 else 1
            val selectedWifis = wifiNets.take(maxWifi)
            for ((idx, w) in selectedWifis.withIndex()) {
                routes += buildBoundSegmentRoute(
                    net = w,
                    label = formatWifiLabel(w, index = idx + 1, totalWifi = selectedWifis.size),
                    isPrimary = routes.isEmpty()
                )
            }
        }

        if ((currentMode.usesCellular && !wifiOnlyMode) || routes.isEmpty()) {
            if (cellNets.isNotEmpty() && (!wifiOnlyMode || routes.isEmpty())) {
                val cell = cellNets.first()
                if (!wifiOnlyMode) {
                    routes += buildBoundSegmentRoute(
                        net = cell,
                        label = "Mobile Data",
                        isPrimary = routes.isEmpty()
                    )
                }
            }
        }

        return routes.ifEmpty { listOf(defaultRoute) }
    }

    private fun formatWifiLabel(net: TrackedNet, index: Int, totalWifi: Int): String {
        val band = MultipathJobSession.wifiBandSuffixFromFrequencyMhz(net.wifiFreqMhz)
        return when {
            band.isNotBlank() && totalWifi >= 2 -> "Wi-Fi $index ($band)"
            band.isNotBlank() -> "Wi-Fi $band"
            totalWifi >= 2 -> "Wi-Fi $index"
            else -> "Wi-Fi"
        }
    }

    private fun buildBoundSegmentRoute(
        net: TrackedNet,
        label: String,
        isPrimary: Boolean
    ): SegmentRoute {
        val bundle = boundClients.computeIfAbsent(net.handle) {
            val boundSockets = TunedSocketFactory(
                delegate = net.network.socketFactory,
                receiveBufferBytes = 256 * 1024
            )
            val perNetDns = SmartDns(
                initialMode = fetcher.smartDns.mode,
                systemLookup = { host -> net.network.getAllByName(host).toList() },
                dohSocketFactory = boundSockets
            )
            val pool = ConnectionPool(24, 3, TimeUnit.MINUTES)
            val dispatcher = Dispatcher().apply {
                maxRequests = 64
                maxRequestsPerHost = 24
            }
            val base = OkHttpClient.Builder()
                .dispatcher(dispatcher)
                .connectionPool(pool)
                .dns(perNetDns)
                .socketFactory(boundSockets)
                .followRedirects(true)
                .followSslRedirects(true)
                .retryOnConnectionFailure(true)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .callTimeout(55, TimeUnit.SECONDS)
                .build()

            val http1 = base.newBuilder()
                .protocols(listOf(Protocol.HTTP_1_1))
                .build()
            val http2 = base.newBuilder()
                .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
                .build()

            BoundClientBundle(
                handle = net.handle,
                smartDns = perNetDns,
                pool = pool,
                http1Client = http1,
                http2Client = http2
            )
        }
        bundle.smartDns.mode = fetcher.smartDns.mode
        return SegmentRoute(
            descriptor = RouteDescriptor(
                id = "net_${net.handle}",
                label = label,
                transport = net.transport,
                isPrimary = isPrimary
            ),
            client = bundle.activeClient(fetcher.forceMultiTcpHttp1)
        )
    }

    /**
     * Deduplicates tracked networks by physical interfaceName (e.g. `wlan0`, `wlan1`, `rmnet_data1`)
     * so handover transitions never count the same physical radio twice.
     */
    private fun deduplicatedNetworks(): List<TrackedNet> {
        val activeNet = runCatching { cm.activeNetwork }.getOrNull()
        val raw = trackedNetworks.values
            .filter { it.hasAddresses }
            .sortedWith(
                compareByDescending<TrackedNet> { it.network == activeNet }
                    .thenByDescending { it.isValidated }
                    .thenByDescending { it.handle }
            )
        val seenInterfaces = HashSet<String>()
        val out = mutableListOf<TrackedNet>()
        for (item in raw) {
            val key = item.interfaceName.ifBlank { "${item.transport.name}_${item.handle}" }
            if (seenInterfaces.add(key)) {
                out += item
            }
        }
        return out
    }

    private fun seedCurrentActiveNetwork() {
        try {
            val net = cm.activeNetwork ?: return
            val caps = cm.getNetworkCapabilities(net) ?: return
            val lp = cm.getLinkProperties(net)
            upsertTrackedNetwork(net, caps, lp)
        } catch (_: Exception) {
        }
    }

    private fun upsertTrackedNetwork(
        network: Network,
        caps: NetworkCapabilities?,
        linkProps: LinkProperties?
    ) {
        val effectiveCaps = caps ?: runCatching { cm.getNetworkCapabilities(network) }.getOrNull() ?: return
        if (!effectiveCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return
        if (effectiveCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)) return

        val effectiveLp = linkProps ?: runCatching { cm.getLinkProperties(network) }.getOrNull()
        val transport = when {
            effectiveCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> RouteTransport.VPN
            effectiveCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> RouteTransport.WIFI
            effectiveCaps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> RouteTransport.ETHERNET
            effectiveCaps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> RouteTransport.CELLULAR
            else -> return
        }
        val iface = effectiveLp?.interfaceName.orEmpty()
        val hasAddr = effectiveLp?.linkAddresses?.isNotEmpty() ?: true
        val isMetered = !effectiveCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val isValidated = effectiveCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val freq = if (transport == RouteTransport.WIFI && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val info = effectiveCaps.transportInfo
            if (info is WifiInfo) runCatching { info.frequency }.getOrDefault(0) else 0
        } else 0

        trackedNetworks[network] = TrackedNet(
            network = network,
            handle = network.networkHandle,
            transport = transport,
            interfaceName = iface,
            hasAddresses = hasAddr,
            isMetered = isMetered,
            isValidated = isValidated,
            wifiFreqMhz = freq
        )
    }

    private fun removeTrackedNetwork(network: Network) {
        trackedNetworks.remove(network)
        val handle = runCatching { network.networkHandle }.getOrNull()
        if (handle != null) {
            boundClients.remove(handle)?.let { bundle ->
                scope.launch { bundle.shutdown() }
            }
        }
    }

    private fun registerPassiveObserver() {
        try {
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    upsertTrackedNetwork(network, null, null)
                    publishSnapshot()
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    upsertTrackedNetwork(network, networkCapabilities, null)
                    publishSnapshot()
                }

                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    upsertTrackedNetwork(network, null, linkProperties)
                    publishSnapshot()
                }

                override fun onLost(network: Network) {
                    removeTrackedNetwork(network)
                    publishSnapshot()
                }
            })
        } catch (_: Exception) {
        }
    }

    private fun createActiveRequestCallback(): ConnectivityManager.NetworkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                upsertTrackedNetwork(network, null, null)
                publishSnapshot()
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                upsertTrackedNetwork(network, networkCapabilities, null)
                publishSnapshot()
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                upsertTrackedNetwork(network, null, linkProperties)
                publishSnapshot()
            }

            override fun onLost(network: Network) {
                removeTrackedNetwork(network)
                publishSnapshot()
            }
        }

    private var activeRequestedMode: NetworkBoostMode = NetworkBoostMode.OFF

    private fun syncRadioRequests() {
        synchronized(requestLock) {
            val currentMode = mode
            val shouldHoldRadios = currentMode != NetworkBoostMode.OFF && leaseHolders.isNotEmpty()
            if (shouldHoldRadios && activeRequestedMode == currentMode && activeRequestCallbacks.isNotEmpty()) {
                return
            }

            // Release any prior active requests when mode changed or all leases ended
            for (cb in activeRequestCallbacks) {
                runCatching { cm.unregisterNetworkCallback(cb) }
            }
            activeRequestCallbacks.clear()
            activeRequestedMode = NetworkBoostMode.OFF

            if (!shouldHoldRadios) return
            activeRequestedMode = currentMode

            // 1. Primary Wi-Fi lease (keeps Wi-Fi awake cleanly alongside cellular)
            try {
                val wifiReq = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                val wifiCb = createActiveRequestCallback()
                cm.requestNetwork(wifiReq, wifiCb)
                activeRequestCallbacks += wifiCb
            } catch (_: Exception) {
            }

            // 2. Cellular lease (forces Android/HyperOS to keep 4G/5G Mobile Data awake while Wi-Fi is connected!)
            if (currentMode.usesCellular) {
                try {
                    val cellReq = NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build()
                    val cellCb = createActiveRequestCallback()
                    cm.requestNetwork(cellReq, cellCb)
                    activeRequestCallbacks += cellCb
                } catch (_: Exception) {
                }
            }

            // 3. Dual Wi-Fi STA+STA Multi-Internet lease (Android 13+ / Xiaomi 17 Ultra HyperOS Dual WLAN)
            if (currentMode.usesDualWifi && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val (supported, systemEnabled) = queryDualWifiSupport()
                if (supported && systemEnabled) {
                    for (band in intArrayOf(ScanResult.WIFI_BAND_24_GHZ, ScanResult.WIFI_BAND_5_GHZ)) {
                        try {
                            val spec = WifiNetworkSpecifier.Builder()
                                .setBand(band)
                                .build()
                            val dualReq = NetworkRequest.Builder()
                                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                                .setNetworkSpecifier(spec)
                                .build()
                            val dualCb = createActiveRequestCallback()
                            cm.requestNetwork(dualReq, dualCb)
                            activeRequestCallbacks += dualCb
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }

    private fun queryDualWifiSupport(): Pair<Boolean, Boolean> {
        val wm = wifiManager ?: return false to false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val supported = runCatching { wm.isStaConcurrencyForMultiInternetSupported }.getOrDefault(false)
            val enabled = supported && runCatching {
                wm.staConcurrencyForMultiInternetMode != WifiManager.WIFI_MULTI_INTERNET_MODE_DISABLED
            }.getOrDefault(false)
            return supported to enabled
        }
        return false to false
    }

    fun publishSnapshot(wifiOnlyMode: Boolean = false) {
        val (dualSupported, dualEnabled) = queryDualWifiSupport()
        val deduped = deduplicatedNetworks()
        val activeNet = runCatching { cm.activeNetwork }.getOrNull()
        val activeCaps = activeNet?.let { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }
        val vpnActive = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true ||
            deduped.any { it.transport == RouteTransport.VPN }

        val activeLabels = if (mode == NetworkBoostMode.OFF) {
            emptyList()
        } else {
            resolveActiveRoutes(wifiOnlyMode).map { r ->
                val matchingIface = deduped.firstOrNull { "net_${it.handle}" == r.descriptor.id }?.interfaceName.orEmpty()
                if (matchingIface.isNotBlank()) "${r.descriptor.label} ($matchingIface)" else r.descriptor.label
            }
        }

        // Also detect Dual Wi-Fi as active if HyperOS already brought up 2 distinct Wi-Fi interfaces (`wlan0` + `wlan1`)
        val liveDualWifiInterfaces = deduped.count { it.transport == RouteTransport.WIFI } >= 2

        _snapshot.value = NetworkBoostSnapshot(
            mode = mode,
            activeLinkLabels = activeLabels,
            dualWifiSupported = dualSupported || liveDualWifiInterfaces,
            dualWifiSystemEnabled = dualEnabled || liveDualWifiInterfaces,
            vpnActive = vpnActive,
            radioLeaseActive = synchronized(requestLock) { activeRequestCallbacks.isNotEmpty() }
        )
    }
}
