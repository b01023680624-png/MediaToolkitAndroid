package com.mediatoolkit.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class SmartDnsTest {

    @Test
    fun sortsIpv4BeforeIpv6WhileKeepingFallback() {
        val v6 = InetAddress.getByName("2606:4700:4700::1111")
        val v4a = InetAddress.getByName("1.1.1.1")
        val v4b = InetAddress.getByName("1.0.0.1")

        val sorted = SmartDns.sortIpv4First(listOf(v6, v4a, v4b))
        assertEquals(3, sorted.size)
        assertTrue(sorted[0] is Inet4Address)
        assertTrue(sorted[1] is Inet4Address)
        assertFalse(sorted[2] is Inet4Address)
        assertEquals("1.1.1.1", sorted[0].hostAddress)
    }

    @Test
    fun parsesDohJsonIpv4AnswersAndIgnoresCnames() {
        val sampleJson = """
            {
              "Status": 0,
              "Answer": [
                {"name": "cdn.example.com", "type": 5, "TTL": 60, "data": "edge.cdn.net."},
                {"name": "edge.cdn.net", "type": 1, "TTL": 60, "data": "104.18.22.10"},
                {"name": "edge.cdn.net", "type": 1, "TTL": 60, "data": "104.18.23.10"}
              ]
            }
        """.trimIndent()

        val ips = SmartDns.parseDohIpv4Answers(sampleJson)
        assertEquals(2, ips.size)
        assertEquals("104.18.22.10", ips[0].hostAddress)
        assertEquals("104.18.23.10", ips[1].hostAddress)
    }

    @Test
    fun dnsModeRoundTripsAndFallsBackSafely() {
        assertEquals(DnsMode.CLOUDFLARE_DOH, DnsMode.fromId("cloudflare"))
        assertEquals(DnsMode.GOOGLE_DOH, DnsMode.fromId("google"))
        assertEquals(DnsMode.SYSTEM_IPV4_FIRST, DnsMode.fromId("unknown"))
        assertTrue(SmartDns.isIpLiteral("1.1.1.1"))
        assertTrue(SmartDns.isIpLiteral("2606:4700::1111"))
        assertFalse(SmartDns.isIpLiteral("vod-adaptive-ak.vimeocdn.com"))
    }
}
