package audio.roomeq.mass

import java.net.URI

/**
 * Picks the Music Assistant address a phone on the LAN should dial.
 *
 * Music Assistant on Kubernetes often publishes the pod CIDR (`10.42.0.0/16`
 * on k3s) in `_mass._tcp` A records. The phone's Wi-Fi is typically a
 * different RFC1918 range. Prefer an address on the same /24 as the phone,
 * then the TXT `base_url` / `internal_url` host, then any other LAN IPv4
 * that is not a known cluster overlay.
 */
fun preferredMassHost(
    advertised: List<String>,
    localIpv4: List<String>,
    txt: Map<String, String> = emptyMap(),
): String? {
    val fromTxt = txtHosts(txt)
    val unique = linkedSetOf<String>()
    for (value in advertised + fromTxt) {
        val host = normaliseHost(value) ?: continue
        unique += host
    }
    if (unique.isEmpty()) return null
    val locals = localIpv4.mapNotNull { normaliseHost(it) }
    return unique.minWithOrNull(compareBy({ hostRank(it, locals) }, { it }))
}

fun txtHosts(txt: Map<String, String>): List<String> {
    val keys = listOf("base_url", "internal_url", "baseurl", "internalurl")
    return keys.mapNotNull { key ->
        val raw = txt.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value
            ?: return@mapNotNull null
        hostFromUrlOrAddress(raw)
    }
}

internal fun hostFromUrlOrAddress(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    if ("://" in trimmed) {
        return runCatching { URI(trimmed).host }.getOrNull()?.let { normaliseHost(it) }
    }
    return normaliseHost(trimmed)
}

internal fun normaliseHost(value: String): String? {
    val trimmed = value.trim().removePrefix("[").removeSuffix("]")
    if (trimmed.isEmpty() || trimmed == "0.0.0.0" || trimmed == "::") return null
    if (trimmed.startsWith("127.") || trimmed == "::1") return null
    return trimmed
}

internal fun hostRank(host: String, localIpv4: List<String>): Int {
    val octets = ipv4(host) ?: return if (':' in host) 80 else 70
    if (isLoopback(octets) || isLinkLocal(octets) || isMulticast(octets)) return 200
    if (localIpv4.any { ipv4(it)?.let { local -> samePrefix(octets, local, 24) } == true }) return 0
    if (localIpv4.any { ipv4(it)?.let { local -> samePrefix(octets, local, 16) } == true }) return 10
    if (isClusterOverlay(octets)) return 90
    if (isRfc1918(octets)) return 20
    return 40
}

private fun ipv4(host: String): IntArray? {
    val parts = host.split('.')
    if (parts.size != 4) return null
    val nums = parts.map { it.toIntOrNull() ?: return null }
    if (nums.any { it !in 0..255 }) return null
    return nums.toIntArray()
}

private fun samePrefix(a: IntArray, b: IntArray, bits: Int): Boolean {
    val bytes = bits / 8
    return (0 until bytes).all { a[it] == b[it] }
}

private fun isRfc1918(o: IntArray): Boolean {
    return o[0] == 10 ||
        (o[0] == 172 && o[1] in 16..31) ||
        (o[0] == 192 && o[1] == 168)
}

private fun isClusterOverlay(o: IntArray): Boolean {
    return (o[0] == 10 && o[1] == 42) ||
        (o[0] == 10 && o[1] == 43) ||
        (o[0] == 10 && o[1] == 244) ||
        (o[0] == 10 && o[1] in 96..111)
}

private fun isLoopback(o: IntArray) = o[0] == 127
private fun isLinkLocal(o: IntArray) = o[0] == 169 && o[1] == 254
private fun isMulticast(o: IntArray) = o[0] in 224..239
