package com.music.laya.proxy

import java.io.IOException
import java.net.IDN
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Keeps the saved hostname intact and gives the native engine a numeric endpoint at startup. */
internal object WireGuardEndpoint {
    private const val DNS_TIMEOUT_MS = 2_500L
    private val endpoint = Regex(
        """^[ \t]*Endpoint[ \t]*=[ \t]*([^\s#:]+):([0-9]+)[ \t]*(?:#[^\r\n]*)?$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE),
    )

    class ConsentRequired : IOException("WireGuard endpoint DNS consent required")
    class ResolutionFailed : IOException("WireGuard endpoint DNS resolution failed")

    private data class Host(val name: String, val range: IntRange)

    private fun namedHost(profile: String): Host? {
        val host = endpoint.find(profile)?.groups?.get(1) ?: return null
        if (host.value.all { it in '0'..'9' || it == '.' }) return null
        val name = runCatching { IDN.toASCII(host.value, IDN.USE_STD3_ASCII_RULES) }.getOrNull() ?: return null
        return Host(name, host.range)
    }

    /** Native still validates the whole profile, using a documentation-only IP. No DNS during import. */
    fun validate(profile: String, allowDns: Boolean, validateNative: (String) -> Unit) {
        val host = namedHost(profile)
        validateNative(if (host == null) profile else profile.replaceRange(host.range, "192.0.2.1"))
        if (host != null && !allowDns) throw ConsentRequired()
    }

    fun resolve(profile: String, lookup: (String) -> InetAddress = InetAddress::getByName): String {
        val host = namedHost(profile) ?: return profile
        val task = FutureTask { lookup(host.name) }
        thread(name = "laya-wireguard-endpoint-dns", isDaemon = true) { task.run() }
        val address = try {
            task.get(DNS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw ResolutionFailed()
        } catch (_: Exception) {
            throw ResolutionFailed()
        } finally {
            task.cancel(true)
        }
        val ip = address.hostAddress ?: throw ResolutionFailed()
        return profile.replaceRange(host.range, if (address is Inet6Address) "[$ip]" else ip)
    }
}
