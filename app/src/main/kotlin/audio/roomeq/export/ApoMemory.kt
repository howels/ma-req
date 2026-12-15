// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.export

import android.content.SharedPreferences
import audio.roomeq.measure.Deviation
import audio.roomeq.measure.EqImmuneKind
import audio.roomeq.measure.EqImmuneRegion
import audio.roomeq.measure.PeqBand
import audio.roomeq.measure.RefineStatus
import audio.roomeq.measure.RememberedApo
import audio.roomeq.measure.SpectrumPoint
import audio.roomeq.measure.TargetCurve
import org.json.JSONArray
import org.json.JSONObject

/** Last cumulative APO for a player, kept in app-private preferences. */
class ApoMemory(private val prefs: SharedPreferences) {
    fun load(playerId: String): RememberedApo? {
        val stored = prefs.getString(key(playerId), null) ?: return null
        return runCatching { decode(stored) }.getOrNull()?.takeIf { it.playerId == playerId }
    }

    fun save(preset: RememberedApo) {
        prefs.edit().putString(key(preset.playerId), encode(preset)).apply()
    }

    private fun key(playerId: String): String {
        val slug = playerId.replace(Regex("[^A-Za-z0-9._-]"), "_").take(96).ifBlank { "player" }
        return "refine.$slug"
    }
}

private fun encode(preset: RememberedApo): String {
    val json = JSONObject()
    json.put("playerId", preset.playerId)
    json.put("exportedAtEpochMs", preset.exportedAtEpochMs)
    json.put("preampDb", preset.preampDb)
    json.put("apoText", preset.apoText)
    json.put("sampleRate", preset.sampleRate)
    json.put("stopped", preset.stopped)
    json.put("target", encodeTarget(preset.target))
    json.put("bands", JSONArray().apply { preset.bands.forEach { put(encodeBand(it)) } })
    json.put("raw", encodeSpectrum(preset.raw))
    json.put("predicted", encodeSpectrum(preset.predicted))
    json.put("immune", JSONArray().apply { preset.immune.forEach { put(encodeRegion(it)) } })
    preset.achievable?.let { json.put("achievable", encodeDeviation(it)) }
    preset.status?.let { json.put("status", it.name) }
    return json.toString()
}

private fun decode(text: String): RememberedApo {
    val json = JSONObject(text)
    val status = json.optString("status", "").takeIf { it.isNotEmpty() }?.let { name ->
        runCatching { RefineStatus.valueOf(name) }.getOrNull()
    }
    return RememberedApo(
        playerId = json.getString("playerId"),
        exportedAtEpochMs = json.getLong("exportedAtEpochMs"),
        target = decodeTarget(json.getJSONObject("target")),
        preampDb = json.getDouble("preampDb"),
        apoText = json.getString("apoText"),
        bands = decodeBands(json.getJSONArray("bands")),
        sampleRate = json.getInt("sampleRate"),
        stopped = json.optBoolean("stopped", false),
        raw = decodeSpectrum(json.getJSONArray("raw")),
        predicted = decodeSpectrum(json.getJSONArray("predicted")),
        immune = decodeRegions(json.optJSONArray("immune")),
        achievable = json.optJSONObject("achievable")?.let { decodeDeviation(it) },
        status = status,
    )
}

private fun encodeTarget(target: TargetCurve): JSONObject = JSONObject()
    .put("bassShelfDb", target.bassShelfDb)
    .put("bassCornerHz", target.bassCornerHz)
    .put("tiltDbPerOctave", target.tiltDbPerOctave)
    .put("referenceHz", target.referenceHz)

private fun decodeTarget(json: JSONObject): TargetCurve = TargetCurve(
    bassShelfDb = json.optDouble("bassShelfDb", 0.0),
    bassCornerHz = json.optDouble("bassCornerHz", 120.0),
    tiltDbPerOctave = json.optDouble("tiltDbPerOctave", 0.0),
    referenceHz = json.optDouble("referenceHz", 1_000.0),
)

private fun encodeBand(band: PeqBand): JSONObject = JSONObject()
    .put("hz", band.frequencyHz)
    .put("gain", band.gainDb)
    .put("q", band.q)

private fun decodeBands(array: JSONArray): List<PeqBand> = List(array.length()) { index ->
    val band = array.getJSONObject(index)
    PeqBand(band.getDouble("hz"), band.getDouble("gain"), band.getDouble("q"))
}

private fun encodeSpectrum(points: List<SpectrumPoint>): JSONArray = JSONArray().apply {
    points.forEach { point ->
        put(JSONObject().put("hz", point.hz).put("db", point.db))
    }
}

private fun decodeSpectrum(array: JSONArray): List<SpectrumPoint> = List(array.length()) { index ->
    val point = array.getJSONObject(index)
    SpectrumPoint(point.getDouble("hz"), point.getDouble("db"))
}

private fun encodeRegion(region: EqImmuneRegion): JSONObject = JSONObject()
    .put("fromHz", region.fromHz)
    .put("toHz", region.toHz)
    .put("predictedImprovementDb", region.predictedImprovementDb)
    .put("observedImprovementDb", region.observedImprovementDb)
    .put("kind", region.kind.name)

private fun decodeRegions(array: JSONArray?): List<EqImmuneRegion> {
    if (array == null) return emptyList()
    return List(array.length()) { index ->
        val region = array.getJSONObject(index)
        val kindName = region.optString("kind", EqImmuneKind.RefineNull.name)
        EqImmuneRegion(
            fromHz = region.getDouble("fromHz"),
            toHz = region.getDouble("toHz"),
            predictedImprovementDb = region.optDouble("predictedImprovementDb", 0.0),
            observedImprovementDb = region.optDouble("observedImprovementDb", 0.0),
            kind = runCatching { EqImmuneKind.valueOf(kindName) }.getOrDefault(EqImmuneKind.RefineNull),
        )
    }
}

private fun encodeDeviation(deviation: Deviation): JSONObject = JSONObject()
    .put("fromHz", deviation.fromHz)
    .put("toHz", deviation.toHz)
    .put("meanAbsDb", deviation.meanAbsDb)
    .put("peakAbsDb", deviation.peakAbsDb)
    .put("peakHz", deviation.peakHz)

private fun decodeDeviation(json: JSONObject): Deviation = Deviation(
    fromHz = json.getDouble("fromHz"),
    toHz = json.getDouble("toHz"),
    meanAbsDb = json.getDouble("meanAbsDb"),
    peakAbsDb = json.getDouble("peakAbsDb"),
    peakHz = json.getDouble("peakHz"),
)
