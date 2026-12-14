// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.mass

import org.json.JSONArray
import org.json.JSONObject

/** Music Assistant API scopes used by MA-REQ. */
object MassScopes {
    const val ALL = "*"
    const val CONFIG_PLAYERS_WRITE = "config.players.write"
}

/**
 * True when [scopes] grant player DSP writes (`config.players.write` or `*`).
 */
fun scopesAllowPlayerConfigWrite(scopes: Collection<String>): Boolean {
    return MassScopes.ALL in scopes || MassScopes.CONFIG_PLAYERS_WRITE in scopes
}

/**
 * Scopes for [roleId] from an `auth/roles` result array. Empty when the role is absent.
 */
fun scopesForRole(roles: JSONArray, roleId: String): List<String> {
    if (roleId.isBlank()) return emptyList()
    for (index in 0 until roles.length()) {
        val role = roles.optJSONObject(index) ?: continue
        if (role.optString("role_id") != roleId) continue
        return scopeList(role.optJSONArray("scopes"))
    }
    return emptyList()
}

/**
 * Whether the `auth/me` user may call `config/players/dsp/save`.
 * Uses [roles] from `auth/roles` when present. Falls back to the builtin
 * `admin` role when the roles list is empty or omits the user.
 */
fun canWritePlayerConfig(user: JSONObject?, roles: JSONArray?): Boolean {
    if (user == null) return false
    val roleId = user.optString("role")
    if (roleId.isBlank()) return false
    if (roles != null && roles.length() > 0) {
        val scopes = scopesForRole(roles, roleId)
        if (scopes.isNotEmpty()) return scopesAllowPlayerConfigWrite(scopes)
    }
    return roleId == "admin"
}

private fun scopeList(scopes: JSONArray?): List<String> {
    if (scopes == null) return emptyList()
    val out = ArrayList<String>(scopes.length())
    for (index in 0 until scopes.length()) {
        val value = scopes.optString(index)
        if (value.isNotBlank()) out += value
    }
    return out
}
