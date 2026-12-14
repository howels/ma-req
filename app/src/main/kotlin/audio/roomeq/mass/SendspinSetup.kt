// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.mass

import org.json.JSONArray
import org.json.JSONObject

/**
 * Values for one Music Assistant Sendspin player-setup FORM step.
 *
 * Always chooses Pair when [connect_method] or [source_input_action] is
 * offered, and pastes [pairingToken] into [pairing_token]. Other fields
 * take their default or first option so the flow can finish without a UI.
 *
 * External Sendspin clients (this app) use `config/players/setup`. The
 * Music Assistant mobile web player uses `sendspin/pair_web_player` instead.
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
            // Prefer pairing the live input over dismissing it.
            "source_input_action" -> {
                val preferred = optionValue(entry, "pair") ?: firstOptionValue(entry)
                if (preferred != null) values.put(key, preferred)
            }
            "pairing_token" -> values.put(key, pairingToken.trim())
            else -> {
                if (!entry.isNull("default_value") && entry.opt("default_value") != null) {
                    values.put(key, entry.get("default_value"))
                } else {
                    val first = firstOptionValue(entry)
                    if (first != null) values.put(key, first)
                }
            }
        }
    }
    return values
}

private fun optionValue(entry: JSONObject, wanted: String): String? {
    val options = entry.optJSONArray("options") ?: return null
    for (i in 0 until options.length()) {
        val option = options.optJSONObject(i) ?: continue
        val value = option.opt("value") ?: continue
        if (value.toString() == wanted) return value.toString()
    }
    return null
}

private fun firstOptionValue(entry: JSONObject): Any? {
    val options = entry.optJSONArray("options") ?: return null
    if (options.length() == 0) return null
    val first = options.optJSONObject(0) ?: return null
    return if (first.has("value")) first.get("value") else null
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
