// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * A spectrum captured at a known digital drive relative to the session volume.
 * [relativeVolumeDb] is 0 at the operator’s chosen measure volume; negative is quieter.
 */
data class LevelSpectrum(
    val relativeVolumeDb: Double,
    val spectrum: List<SpectrumPoint>,
)

data class CompressionOptions(
    /** High-minus-low divergence that marks compression after 1 kHz alignment. */
    val minCompressionDb: Double = 2.0,
    val minOctaves: Double = 1.0 / 6.0,
    val maxImmuneOctaves: Double = 1.0,
    /** Deep dip relative to neighbours that stays fixed across levels. */
    val deepNotchDb: Double = 8.0,
)

/**
 * Multi-level comparison result. [score] is quieter-minus-louder after 1 kHz
 * alignment (positive = compression). [regions] are boost-blocked bands with
 * [EqImmuneKind.Compression] or [EqImmuneKind.FixedNull].
 */
data class CompressionMap(
    val score: List<SpectrumPoint>,
    val regions: List<EqImmuneRegion>,
)

/**
 * Compares level-normalised spectra and returns a compression map: the
 * per-bin divergence curve plus regions where boost is unsafe or futile.
 *
 * Spectra are aligned at [alignAtHz] before the comparison. Runs wider than
 * [CompressionOptions.maxImmuneOctaves] are left for the fitter as slope.
 */
fun detectCompressionRegions(
    levels: List<LevelSpectrum>,
    fromHz: Double,
    toHz: Double,
    alignAtHz: Double = 1_000.0,
    options: CompressionOptions = CompressionOptions(),
): CompressionMap {
    require(levels.size >= 2) { "Need at least two drive levels" }
    val sorted = levels.sortedBy { it.relativeVolumeDb }
    val low = sorted.first()
    val high = sorted.last()
    require(low.spectrum.isNotEmpty() && low.spectrum.size == high.spectrum.size) {
        "Level spectra must share a frequency grid"
    }
    val lowOffset = interpolateDb(low.spectrum, alignAtHz)
    val highOffset = interpolateDb(high.spectrum, alignAtHz)
    val flagged = BooleanArray(low.spectrum.size)
    val score = DoubleArray(low.spectrum.size)
    val dip = DoubleArray(low.spectrum.size)
    val compressedBin = BooleanArray(low.spectrum.size)
    val nullBin = BooleanArray(low.spectrum.size)
    for (i in low.spectrum.indices) {
        val hz = low.spectrum[i].hz
        require(abs(hz - high.spectrum[i].hz) < 1e-4) { "Spectra must share a frequency grid" }
        if (hz !in fromHz..toHz) continue
        val lowDb = low.spectrum[i].db - lowOffset
        val highDb = high.spectrum[i].db - highOffset
        val compression = lowDb - highDb
        score[i] = compression
        // Depth below a local one-octave neighbourhood on the quiet sweep.
        val neighbour = neighbourhoodMean(low.spectrum, i, octave = 1.0) - lowOffset
        dip[i] = neighbour - lowDb
        compressedBin[i] = compression >= options.minCompressionDb
        nullBin[i] = dip[i] >= options.deepNotchDb && abs(compression) < options.minCompressionDb
        flagged[i] = compressedBin[i] || nullBin[i]
    }
    for (i in 1 until flagged.size - 1) {
        if (flagged[i] || !flagged[i - 1] || !flagged[i + 1]) continue
        val octaves = abs(log2(low.spectrum[i + 1].hz / low.spectrum[i - 1].hz))
        if (octaves < options.minOctaves) flagged[i] = true
    }
    val scoreCurve = low.spectrum.mapIndexed { i, point ->
        SpectrumPoint(point.hz, score[i])
    }
    val regions = ArrayList<EqImmuneRegion>()
    var index = 0
    while (index < flagged.size) {
        if (!flagged[index]) {
            index++
            continue
        }
        var end = index
        while (end + 1 < flagged.size && flagged[end + 1]) end++
        val from = low.spectrum[index].hz
        val to = low.spectrum[end].hz
        val width = if (to > from) log2(to / from) else 0.0
        var sumScore = 0.0
        var sumDip = 0.0
        var compressionBins = 0
        var nullBins = 0
        val count = end - index + 1
        for (k in index..end) {
            sumScore += score[k]
            sumDip += dip[k]
            if (compressedBin[k]) compressionBins++
            if (nullBin[k]) nullBins++
        }
        val keep = width + 1e-9 < options.maxImmuneOctaves &&
            (width + 1e-9 >= options.minOctaves || sumDip / count >= options.deepNotchDb)
        if (keep) {
            val pad = 2.0.pow(1.0 / 24.0)
            val kind = if (compressionBins >= nullBins) {
                EqImmuneKind.Compression
            } else {
                EqImmuneKind.FixedNull
            }
            regions += EqImmuneRegion(
                fromHz = from / pad,
                toHz = to * pad,
                predictedImprovementDb = sumScore / count,
                observedImprovementDb = 0.0,
                kind = kind,
            )
        }
        index = end + 1
    }
    return CompressionMap(score = scoreCurve, regions = unionCompression(regions))
}

/** Power-mean merge of compression score curves that share a frequency grid. */
fun averageCompressionScores(curves: List<List<SpectrumPoint>>): List<SpectrumPoint> {
    if (curves.isEmpty()) return emptyList()
    if (curves.size == 1) return curves.first()
    return averageSpectra(curves)
}

/** Pointwise maximum of compression score curves (worst-case map). */
fun maxCompressionScores(curves: List<List<SpectrumPoint>>): List<SpectrumPoint> {
    require(curves.isNotEmpty())
    val first = curves.first()
    return first.mapIndexed { index, point ->
        var peak = point.db
        for (curve in curves.drop(1)) {
            require(curve.size == first.size)
            if (curve[index].db > peak) peak = curve[index].db
        }
        SpectrumPoint(point.hz, peak)
    }
}

private fun neighbourhoodMean(points: List<SpectrumPoint>, index: Int, octave: Double): Double {
    val centre = points[index].hz
    val lo = centre / 2.0.pow(octave / 2.0)
    val hi = centre * 2.0.pow(octave / 2.0)
    var sum = 0.0
    var n = 0
    for (point in points) {
        if (point.hz in lo..hi) {
            sum += point.db
            n++
        }
    }
    return if (n == 0) points[index].db else sum / n
}

private fun unionCompression(regions: List<EqImmuneRegion>): List<EqImmuneRegion> {
    if (regions.isEmpty()) return emptyList()
    val sorted = regions.sortedBy { it.fromHz }
    val merged = ArrayList<EqImmuneRegion>()
    var current = sorted.first()
    for (next in sorted.drop(1)) {
        val touch = current.toHz * 2.0.pow(1.0 / 12.0)
        if (next.fromHz <= touch && current.kind == next.kind) {
            current = EqImmuneRegion(
                fromHz = min(current.fromHz, next.fromHz),
                toHz = max(current.toHz, next.toHz),
                predictedImprovementDb = max(current.predictedImprovementDb, next.predictedImprovementDb),
                observedImprovementDb = min(current.observedImprovementDb, next.observedImprovementDb),
                kind = current.kind,
            )
        } else if (next.fromHz <= touch) {
            // Different kinds that touch stay separate so the graph can colour them.
            merged += current
            current = next
        } else {
            merged += current
            current = next
        }
    }
    merged += current
    return merged
}

private fun interpolateDb(points: List<SpectrumPoint>, hz: Double): Double {
    require(points.isNotEmpty())
    if (hz <= points.first().hz) return points.first().db
    if (hz >= points.last().hz) return points.last().db
    var lo = 0
    var hi = points.size - 1
    while (hi - lo > 1) {
        val mid = (lo + hi) ushr 1
        if (points[mid].hz <= hz) lo = mid else hi = mid
    }
    val span = ln(points[hi].hz / points[lo].hz)
    if (span == 0.0) return points[lo].db
    val t = ln(hz / points[lo].hz) / span
    return points[lo].db + t * (points[hi].db - points[lo].db)
}
