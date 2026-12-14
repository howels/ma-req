// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

data class ServerEndpoint(
    val host: String,
    val port: Int,
    /** True when the address was entered as https or wss. A bare host stays cleartext. */
    val secure: Boolean,
)

/**
 * A bare host is cleartext, which is how Music Assistant is served on a LAN.
 * An https or wss prefix is kept as TLS and is not rewritten to cleartext.
 */
fun parseEndpoint(hostField: String, portField: String): ServerEndpoint {
    var raw = hostField.trim()
    val lower = raw.lowercase()
    val scheme = listOf("https://", "http://", "wss://", "ws://").firstOrNull { lower.startsWith(it) }
    val secure = scheme == "https://" || scheme == "wss://"
    if (scheme != null) raw = raw.substring(scheme.length)
    raw = raw.substringBefore('/').substringBefore('?')
    require('@' !in raw) { "Host is not valid" }
    require(raw.count { it == ':' } <= 1) { "Host is not valid" }
    val host: String
    val port: Int
    if (':' in raw) {
        host = raw.substringBefore(':')
        port = raw.substringAfter(':').toIntOrNull() ?: portField.toIntOrNull() ?: 8095
    } else {
        host = raw
        port = portField.toIntOrNull() ?: 8095
    }
    require(host.matches(HOST)) { "Enter the Music Assistant host" }
    require(port in 1..65535) { "Port is not valid" }
    return ServerEndpoint(host, port, secure)
}

private val HOST = Regex("[A-Za-z0-9](?:[A-Za-z0-9.-]{0,253}[A-Za-z0-9])?")
