// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.audio

import audio.roomeq.measure.PeqBand
import org.json.JSONArray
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

/**
 * Copy of [config] with DSP enabled and a parametric EQ that matches Import APO/REW
 * Preset for all channels: peaking bands and a shared preamp. Other filters stay.
 * Replaces the first `parametric_eq` filter, or appends one when none exists.
 * Clears `preset_id` the same way `config/players/dsp/save` does for a manual edit.
 */
fun dspWithParametricEq(
    config: JSONObject,
    bands: List<PeqBand>,
    preampDb: Double,
): JSONObject {
    val copy = JSONObject(config.toString())
    copy.put("enabled", true)
    copy.put("preset_id", JSONObject.NULL)
    val peqBands = JSONArray()
    for (band in bands) {
        peqBands.put(
            JSONObject()
                .put("frequency", band.frequencyHz)
                .put("q", band.q)
                .put("gain", band.gainDb)
                .put("type", "peak")
                .put("enabled", true)
                .put("channel", "ALL"),
        )
    }
    val peq = JSONObject()
        .put("type", "parametric_eq")
        .put("enabled", true)
        .put("preamp", preampDb)
        .put("per_channel_preamp", JSONObject())
        .put("bands", peqBands)
    val filters = copy.optJSONArray("filters") ?: JSONArray().also { copy.put("filters", it) }
    var replaced = false
    for (index in 0 until filters.length()) {
        val filter = filters.optJSONObject(index) ?: continue
        if (filter.optString("type") != "parametric_eq") continue
        filters.put(index, peq)
        replaced = true
        break
    }
    if (!replaced) {
        filters.put(peq)
    }
    return copy
}
