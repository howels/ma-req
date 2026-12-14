// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import kotlin.math.abs

/** Error of one curve against another inside a frequency band. */
data class Deviation(
    val fromHz: Double,
    val toHz: Double,
    val meanAbsDb: Double,
    val peakAbsDb: Double,
    val peakHz: Double,
)

/**
 * Difference [curve] minus [reference] between [fromHz] and [toHz].
 * Both lists must share a frequency grid.
 * When [alignAtHz] is set, a constant is removed so the difference is 0 dB
 * at that frequency. That drops a broadband level shift, such as the preamp,
 * and leaves the tonal error.
 */
fun deviationBetween(
    curve: List<SpectrumPoint>,
    reference: List<SpectrumPoint>,
    fromHz: Double,
    toHz: Double,
    alignAtHz: Double? = null,
): Deviation {
    require(curve.size == reference.size && curve.isNotEmpty()) { "Curves must share a frequency grid" }
    val inBand = curve.indices.filter { index ->
        val hz = curve[index].hz
        abs(hz - reference[index].hz) < 1e-6 && hz in fromHz..toHz
    }
    require(inBand.isNotEmpty()) { "No points inside $fromHz to $toHz Hz" }
    val raw = DoubleArray(inBand.size) { slot ->
        val index = inBand[slot]
        curve[index].db - reference[index].db
    }
    val offset = if (alignAtHz == null) {
        0.0
    } else {
        val curveDb = interpolate(curve, alignAtHz)
        val referenceDb = interpolate(reference, alignAtHz)
        curveDb - referenceDb
    }
    var sum = 0.0
    var peak = 0.0
    var peakHz = curve[inBand.first()].hz
    for (slot in raw.indices) {
        val delta = abs(raw[slot] - offset)
        sum += delta
        if (delta >= peak) {
            peak = delta
            peakHz = curve[inBand[slot]].hz
        }
    }
    return Deviation(fromHz, toHz, sum / raw.size, peak, peakHz)
}

fun deviationFromTarget(
    curve: List<SpectrumPoint>,
    target: TargetCurve,
    fromHz: Double,
    toHz: Double,
): Deviation {
    val reference = curve.map { SpectrumPoint(it.hz, target.dbAt(it.hz)) }
    return deviationBetween(curve, reference, fromHz, toHz)
}

private fun interpolate(points: List<SpectrumPoint>, hz: Double): Double {
    if (hz <= points.first().hz) return points.first().db
    if (hz >= points.last().hz) return points.last().db
    var lo = 0
    var hi = points.size - 1
    while (hi - lo > 1) {
        val mid = (lo + hi) ushr 1
        if (points[mid].hz <= hz) lo = mid else hi = mid
    }
    val span = kotlin.math.ln(points[hi].hz / points[lo].hz)
    val t = kotlin.math.ln(hz / points[lo].hz) / span
    return points[lo].db + t * (points[hi].db - points[lo].db)
}
