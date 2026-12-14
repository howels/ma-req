// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.audio

import org.json.JSONObject

/** Copy of a player DSP config with the chain enabled or disabled, filters left in place. */
fun dspWithEnabled(config: JSONObject, enabled: Boolean): JSONObject {
    val copy = JSONObject(config.toString())
    copy.put("enabled", enabled)
    return copy
}

/** True when the chain is enabled and contains an enabled parametric EQ with at least one band. */
fun dspAppliesParametricEq(config: JSONObject): Boolean {
    if (!config.optBoolean("enabled", false)) return false
    val filters = config.optJSONArray("filters") ?: return false
    for (index in 0 until filters.length()) {
        val filter = filters.optJSONObject(index) ?: continue
        if (filter.optString("type") != "parametric_eq") continue
        if (!filter.optBoolean("enabled", true)) continue
        val bands = filter.optJSONArray("bands") ?: continue
        if (bands.length() > 0) return true
    }
    return false
}
