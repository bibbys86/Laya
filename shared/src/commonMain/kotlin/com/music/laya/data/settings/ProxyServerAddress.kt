package com.music.laya.data.settings

data class ProxyServerAddress private constructor(val scheme: String, val host: String, val port: Int) {
    override fun toString(): String = format(scheme, host, port.toString())

    companion object {
        private val endpoint = Regex(
            """(https?|socks5h?)://([A-Za-z0-9.-]+|\[[0-9A-Fa-f:.]+\]):([0-9]{1,5})/?""",
            RegexOption.IGNORE_CASE,
        )

        fun parse(text: String): ProxyServerAddress? {
            val (_, protocol, name, portText) = endpoint.matchEntire(text.trim())?.groupValues ?: return null
            val port = portText.toInt().takeIf { it in 1..65535 } ?: return null
            val host = name.removeSurrounding("[", "]")
            if (host.length > 253 || host.none { it.isLetterOrDigit() }) return null
            if (name.startsWith("[") && ':' !in host) return null
            return ProxyServerAddress(protocol.lowercase().removeSuffix("h"), host, port)
        }

        fun format(scheme: String, host: String, port: String): String {
            if (host.isBlank() || port.isBlank()) return ""
            val authority = if (':' in host && !host.startsWith("[")) "[$host]" else host
            val protocol = if (scheme == "socks5") "socks5h" else scheme
            return "$protocol://$authority:$port"
        }
    }
}
