// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.mass

import org.json.JSONArray
import org.json.JSONObject

/**
 * Values for one Music Assistant Sendspin player-setup FORM step.
 *
 * Always chooses Pair when [connect_method] is offered, and pastes
 * [pairingToken] into [pairing_token]. Other fields take their default
 * or first option so the flow can finish without a UI.
 */
fun valuesForSendspinSetupStep(step: JSONObject, pairingToken: String): JSONObject {
    val values = JSONObject()
    val entries = step.optJSONArray("entries") ?: return values
    for (i in 0 until entries.length()) {
        val entry = entries.optJSONObject(i) ?: continue
        val key = entry.optString("key")
        if (key.isBlank()) continue
        when (key) {
            "connect_method" -> values.put(key, "pair")
            "pairing_token" -> values.put(key, pairingToken.trim())
            else -> {
                if (!entry.isNull("default_value") && entry.opt("default_value") != null) {
                    values.put(key, entry.get("default_value"))
                } else {
                    val options = entry.optJSONArray("options")
                    if (options != null && options.length() > 0) {
                        val first = options.optJSONObject(0)
                        if (first != null && first.has("value")) {
                            values.put(key, first.get("value"))
                        }
                    }
                }
            }
        }
    }
    return values
}

fun setupFlowFinished(step: JSONObject): Boolean {
    val type = step.optString("type")
    return type == "finish" || type == "create_entry"
}

fun setupFlowAbortReason(step: JSONObject): String? {
    if (step.optString("type") != "abort") return null
    return step.optString("reason").ifBlank { "aborted" }
}

/** Abort reasons that mean pairing is already done or unnecessary. */
fun setupFlowAbortIsSettled(reason: String): Boolean {
    return reason == "already_paired" ||
        reason == "nothing_to_configure" ||
        reason == "already_configured"
}

fun findPlayerObject(players: JSONArray, playerId: String): JSONObject? {
    for (i in 0 until players.length()) {
        val item = players.optJSONObject(i) ?: continue
        if (item.optString("player_id") == playerId) return item
    }
    return null
}
