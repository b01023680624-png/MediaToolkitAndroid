package com.mediatoolkit.android.core

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class MultiNetworkBoostTest {

    @Test
    fun networkBoostModeRoundTripsAndFlagsCapabilities() {
        assertEquals(NetworkBoostMode.OFF, NetworkBoostMode.fromId(null))
        assertEquals(NetworkBoostMode.OFF, NetworkBoostMode.fromId("unknown"))
        assertEquals(NetworkBoostMode.WIFI_PLUS_CELLULAR, NetworkBoostMode.fromId("wifi_cell"))
        assertEquals(NetworkBoostMode.DUAL_WIFI, NetworkBoostMode.fromId("dual_wifi"))
        assertEquals(NetworkBoostMode.ALL_AVAILABLE, NetworkBoostMode.fromId("all"))

        assertFalse(NetworkBoostMode.OFF.usesCellular)
        assertFalse(NetworkBoostMode.OFF.usesDualWifi)
        assertTrue(NetworkBoostMode.WIFI_PLUS_CELLULAR.usesCellular)
        assertFalse(NetworkBoostMode.WIFI_PLUS_CELLULAR.usesDualWifi)
        assertFalse(NetworkBoostMode.DUAL_WIFI.usesCellular)
        assertTrue(NetworkBoostMode.DUAL_WIFI.usesDualWifi)
        assertTrue(NetworkBoostMode.ALL_AVAILABLE.usesCellular)
        assertTrue(NetworkBoostMode.ALL_AVAILABLE.usesDualWifi)

        assertEquals("2.4G", MultipathJobSession.wifiBandSuffixFromFrequencyMhz(2412))
        assertEquals("5G", MultipathJobSession.wifiBandSuffixFromFrequencyMhz(5180))
        assertEquals("6G", MultipathJobSession.wifiBandSuffixFromFrequencyMhz(6175))
        assertEquals("", MultipathJobSession.wifiBandSuffixFromFrequencyMhz(0))
    }

    @Test
    fun warmupProbeCapsUntestedSecondaryRouteToTwoWorkers() {
        // Secondary link has 0 completed segments & 0 measured speed, already holding 2 probe workers:
        // additional workers must go to Primary instead of piling onto the unverified link.
        val candidates = listOf(
            RouteCandidate(id = "wifi1", isPrimary = true, inFlight = 2, completedSegments = 0, speedBytesPerSec = 0L),
            RouteCandidate(id = "cell", isPrimary = false, inFlight = 2, completedSegments = 0, speedBytesPerSec = 0L)
        )
        val chosenIdx = MultipathJobSession.chooseBestRouteIndex(
            candidates = candidates,
            totalWorkers = 12,
            remainingQueueSegments = 500
        )
        assertEquals(0, chosenIdx)

        // When secondary has 0 in-flight and primary already has 2 in-flight, secondary gets probed!
        val probeCandidates = listOf(
            RouteCandidate(id = "wifi1", isPrimary = true, inFlight = 2, completedSegments = 0, speedBytesPerSec = 0L),
            RouteCandidate(id = "cell", isPrimary = false, inFlight = 0, completedSegments = 0, speedBytesPerSec = 0L)
        )
        val probeIdx = MultipathJobSession.chooseBestRouteIndex(
            candidates = probeCandidates,
            totalWorkers = 12,
            remainingQueueSegments = 500
        )
        assertEquals(1, probeIdx)
    }

    @Test
    fun balancesWorkersProportionallyAndSkipsSlowLinksOnFinalTail() {
        // Fast 5G (6 MB/s) vs Moderate Wi-Fi (2 MB/s) with 12 workers in mid-download (300 segments left)
        val midQueue = listOf(
            RouteCandidate(id = "wifi", isPrimary = true, inFlight = 3, completedSegments = 40, speedBytesPerSec = 2L * 1024L * 1024L),
            RouteCandidate(id = "5g", isPrimary = false, inFlight = 4, completedSegments = 80, speedBytesPerSec = 6L * 1024L * 1024L)
        )
        val midPick = MultipathJobSession.chooseBestRouteIndex(
            candidates = midQueue,
            totalWorkers = 12,
            remainingQueueSegments = 300
        )
        // 5G has 75% weight (0.75 -> ratio 4/0.75 = 5.33) vs Wi-Fi 25% weight (0.25 -> ratio 3/0.25 = 12.0)
        assertEquals(1, midPick)

        // Tail-straggler guard: only 8 segments left (<= 12 workers), Primary Wi-Fi is 5 MB/s,
        // Secondary link is very slow (300 KB/s = 6% of fastest < 35% threshold) -> must pick fast link!
        val tailCandidates = listOf(
            RouteCandidate(id = "wifi_fast", isPrimary = true, inFlight = 6, completedSegments = 200, speedBytesPerSec = 5L * 1024L * 1024L),
            RouteCandidate(id = "cell_slow", isPrimary = false, inFlight = 0, completedSegments = 10, speedBytesPerSec = 300L * 1024L)
        )
        val tailPick = MultipathJobSession.chooseBestRouteIndex(
            candidates = tailCandidates,
            totalWorkers = 12,
            remainingQueueSegments = 8
        )
        assertEquals(0, tailPick)
    }

    @Test
    fun autoDisablesIpLockedOrUnreachableSecondaryRouteAndContinuesOnPrimary() {
        val dummyClient = OkHttpClient()
        val wifiRoute = SegmentRoute(
            descriptor = RouteDescriptor(id = "net_1", label = "Wi-Fi 5G", transport = RouteTransport.WIFI, isPrimary = true),
            client = dummyClient
        )
        val cellRoute = SegmentRoute(
            descriptor = RouteDescriptor(id = "net_2", label = "Mobile Data", transport = RouteTransport.CELLULAR, isPrimary = false),
            client = dummyClient
        )

        val session = MultipathJobSession { listOf(wifiRoute, cellRoute) }
        val logs = mutableListOf<String>()

        // Worker 1 is active on Primary (net_1) while Worker 2 requests a route -> Worker 2 gets Secondary (net_2)
        val lease1 = session.acquirePrimaryOnly()
        session.onChunkBytes("net_1", 128_000L)
        session.onSegmentSuccess("net_1")

        val lease2 = session.acquireRoute(totalWorkers = 8, remainingQueueSegments = 100)
        lease1.release()
        assertEquals("net_2", lease2.route.descriptor.id)
        assertTrue(session.formatLiveBoostLine().startsWith("⚡ Boost: Wi-Fi 5G"))

        // Secondary route gets HTTP 403 (IP-locked token) after Primary already succeeded ->
        // immediately disables secondary route, logs once, and instructs caller to retry on Primary!
        val shouldRetryOnPrimary = session.onAuthHttpError("net_2", 403) { logs += it }
        lease2.release()
        assertTrue(shouldRetryOnPrimary)
        assertEquals(1, logs.size)
        assertTrue(logs.first().contains("locked to Primary IP"))

        // Subsequent segment acquisitions ONLY use Primary Wi-Fi, and boost line hides disabled route
        repeat(5) {
            val l = session.acquireRoute(totalWorkers = 8, remainingQueueSegments = 90)
            assertEquals("net_1", l.route.descriptor.id)
            l.release()
        }
        assertEquals("", session.formatLiveBoostLine())

        // Primary HTTP 403 must NOT be swallowed as a secondary failover
        assertFalse(session.onAuthHttpError("net_1", 403) { logs += it })
    }

    @Test
    fun smartDnsUsesPerNetworkSystemLookupAndSortsIpv4First() {
        val v6 = InetAddress.getByName("2606:4700:4700::1111")
        val v4 = InetAddress.getByName("104.18.10.20")
        var customLookupCalls = 0

        val perNetDns = SmartDns(
            initialMode = DnsMode.SYSTEM_IPV4_FIRST,
            systemLookup = { _ ->
                customLookupCalls++
                listOf(v6, v4)
            }
        )

        val res = perNetDns.lookup("cdn.example.test")
        assertEquals(1, customLookupCalls)
        assertEquals("104.18.10.20", res.first().hostAddress)
    }
}
