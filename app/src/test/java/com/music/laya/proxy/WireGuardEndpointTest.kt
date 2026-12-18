package com.music.laya.proxy

import java.net.InetAddress
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WireGuardEndpointTest {
    private val domain = "[Peer]\r\nEndpoint = vpn.example.com:51820 # home\r\n"

    @Test
    fun domainRequiresConsentAfterNativeValidation() {
        var validated = ""
        assertThrows(WireGuardEndpoint.ConsentRequired::class.java) {
            WireGuardEndpoint.validate(domain, allowDns = false) { validated = it }
        }
        assertEquals(domain.replace("vpn.example.com", "192.0.2.1"), validated)
        WireGuardEndpoint.validate(domain, allowDns = true) {
            assertEquals(validated, it)
        }
    }

    @Test
    fun savedHostnameIsResolvedAgainAndIpv6IsBracketed() {
        val v4 = InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 2))
        val v6 = InetAddress.getByAddress(ByteArray(16).apply { this[15] = 2 })
        val first = WireGuardEndpoint.resolve(domain) {
            assertEquals("vpn.example.com", it)
            v4
        }
        val second = WireGuardEndpoint.resolve(domain) { v6 }
        assertEquals(domain.replace("vpn.example.com", "192.0.2.2"), first)
        assertEquals(domain.replace("vpn.example.com", "[${v6.hostAddress}]"), second)
    }

    @Test
    fun literalAddressesNeverTriggerDns() {
        for (host in listOf("192.0.2.1", "[2001:db8::1]")) {
            val numeric = domain.replace("vpn.example.com", host)
            WireGuardEndpoint.validate(numeric, allowDns = false) { assertEquals(numeric, it) }
            assertEquals(numeric, WireGuardEndpoint.resolve(numeric) { error("Unexpected DNS lookup") })
        }
    }

    @Test
    fun unresolvedHostnameCannotReachNativeStartup() {
        val error = assertThrows(WireGuardEndpoint.ResolutionFailed::class.java) {
            WireGuardEndpoint.resolve(domain) { throw UnknownHostException("unresolvable") }
        }
        assertTrue(error.message.orEmpty().contains("resolution failed"))
    }
}
