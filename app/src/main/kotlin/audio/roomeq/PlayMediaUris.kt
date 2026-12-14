// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq

import audio.roomeq.sendspin.isSendspinClientId

private val BLOCKED_SCHEMES = setOf(
    "javascript",
    "data",
    "file",
    "content",
    "about",
    "blob",
)

/**
 * Optional Sendspin live-input override. Blank means the phone's own
 * `instance://audio_source/<client_id>` URI. A non-blank value must be that
 * Audio Source form so `play_media` cannot select an arbitrary MA target.
 */
fun isAllowedSendspinLiveUri(uri: String): Boolean {
    val trimmed = uri.trim()
    if (trimmed.isEmpty()) return true
    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd <= 0) return false
    val instanceId = trimmed.substring(0, schemeEnd)
    if (instanceId.isBlank() || '/' in instanceId || ':' in instanceId) return false
    val rest = trimmed.substring(schemeEnd + 3)
    if (!rest.startsWith("audio_source/")) return false
    val clientId = rest.removePrefix("audio_source/")
    return isSendspinClientId(clientId) && '/' !in clientId
}

/**
 * Music Assistant library / provider URI for a MassFile sweep. Rejects
 * schemes that would execute or read local device content, and rejects
 * bare paths without a provider scheme.
 */
fun isAllowedMassSweepUri(uri: String): Boolean {
    val trimmed = uri.trim()
    if (trimmed.isEmpty()) return false
    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd <= 0) return false
    val scheme = trimmed.substring(0, schemeEnd).lowercase()
    if (scheme.isEmpty() || !SCHEME.matches(scheme)) return false
    if (scheme in BLOCKED_SCHEMES) return false
    if (scheme == "ws" || scheme == "wss") return false
    val path = trimmed.substring(schemeEnd + 3)
    return path.isNotBlank()
}

fun requireAllowedSendspinLiveUri(uri: String) {
    require(isAllowedSendspinLiveUri(uri)) {
        "Live input URI must be blank or an Audio Source URI (instance://audio_source/<client_id>)."
    }
}

fun requireAllowedMassSweepUri(uri: String) {
    require(isAllowedMassSweepUri(uri)) {
        "Enter a Music Assistant library or filesystem URI for the sweep (for example filesystem_local://…)."
    }
}

private val SCHEME = Regex("^[a-z][a-z0-9_+-]*$")
