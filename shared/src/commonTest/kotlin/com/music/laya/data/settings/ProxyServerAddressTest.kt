package com.music.laya.data.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ProxyServerAddressTest {
    @Test
    fun acceptsHttpHttpsAndSocksUrls() {
        val http = assertNotNull(ProxyServerAddress.parse(" http://192.0.2.1:8080 "))
        assertEquals("http", http.scheme)
        assertEquals("192.0.2.1", http.host)
        assertEquals(8080, http.port)
        assertEquals("https", ProxyServerAddress.parse("HTTPS://proxy.example:443/")?.scheme)
        val socks = assertNotNull(ProxyServerAddress.parse("socks5h://[2001:db8::1]:1080"))
        assertEquals("socks5", socks.scheme)
        assertEquals("2001:db8::1", socks.host)
        assertEquals("socks5h://[2001:db8::1]:1080", socks.toString())
        assertEquals("socks5", ProxyServerAddress.parse("socks5://proxy.example:1080")?.scheme)
    }

    @Test
    fun rejectsOtherUrlsAndInvalidPorts() {
        listOf(
            "ftp://proxy.example:21", "http://proxy.example", "http://proxy.example:0",
            "http://proxy.example:65536", "http://proxy.example:80/path",
            "http://proxy.example:80?key=value", "socks5h://user:pass@proxy.example:1080",
            "socks5h://[127.0.0.1]:1080", "socks5h://2001:db8::1:1080",
        ).forEach { assertNull(ProxyServerAddress.parse(it), it) }
    }
}
