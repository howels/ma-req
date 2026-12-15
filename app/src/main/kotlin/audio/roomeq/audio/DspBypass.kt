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
 * Disables every `convolution` filter so peaking EQ and IR correction are not combined.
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
    disableFiltersOfType(filters, "convolution")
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

/**
 * Copy of [config] with DSP enabled and a convolution filter pointing at [irId].
 * Disables every `parametric_eq` so peaking EQ and IR correction are not combined.
 * Replaces the first `convolution` filter, or appends one when none exists.
 */
fun dspWithConvolution(
    config: JSONObject,
    irId: String,
    gainDb: Double,
): JSONObject {
    require(irId.isNotBlank()) { "Convolution needs an impulse-response id from Music Assistant" }
    val copy = JSONObject(config.toString())
    copy.put("enabled", true)
    copy.put("preset_id", JSONObject.NULL)
    val convolution = JSONObject()
        .put("type", "convolution")
        .put("enabled", true)
        .put("ir_id", irId)
        .put("gain", gainDb.coerceIn(-60.0, 0.0))
    val filters = copy.optJSONArray("filters") ?: JSONArray().also { copy.put("filters", it) }
    disableFiltersOfType(filters, "parametric_eq")
    var replaced = false
    for (index in 0 until filters.length()) {
        val filter = filters.optJSONObject(index) ?: continue
        if (filter.optString("type") != "convolution") continue
        filters.put(index, convolution)
        replaced = true
        break
    }
    if (!replaced) {
        filters.put(convolution)
    }
    return copy
}

private fun disableFiltersOfType(filters: JSONArray, type: String) {
    for (index in 0 until filters.length()) {
        val filter = filters.optJSONObject(index) ?: continue
        if (filter.optString("type") != type) continue
        filter.put("enabled", false)
        if (type == "parametric_eq") {
            filter.put("bands", JSONArray())
            filter.put("preamp", 0.0)
        }
        if (type == "convolution") {
            filter.put("ir_id", "")
        }
    }
}
